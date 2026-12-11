package dev.dubr1k.gigaam.ui

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.core.content.FileProvider
import dev.dubr1k.gigaam.R
import dev.dubr1k.gigaam.core.export.ExportFormat
import dev.dubr1k.gigaam.core.export.TranscriptExporter
import dev.dubr1k.gigaam.share.ArchiveRequest
import dev.dubr1k.gigaam.share.ArchiveSource
import dev.dubr1k.gigaam.share.JournalArchive
import dev.dubr1k.gigaam.share.shareFileIntent
import dev.dubr1k.gigaam.share.stagedTextFile
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.ArrayList
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal sealed interface JournalTransferEvent {
    data class Share(val chooser: Intent) : JournalTransferEvent
    data class CreateArchive(val suggestedName: String) : JournalTransferEvent
    data class Notice(val message: Int) : JournalTransferEvent
}

/**
 * Owns pending Save ZIP while the system picker is on screen and owns all
 * preparation jobs. Its ViewModel scope survives composition and rotation.
 */
internal class JournalTransferController(
    private val context: Context,
    private val scope: CoroutineScope,
) {
    private val outgoing = Channel<JournalTransferEvent>(Channel.UNLIMITED)
    val events = outgoing.receiveAsFlow()

    private data class Pending(val selection: JournalSelection)
    private var pending: Pending? = null
    private var busy = false

    fun onAction(action: JournalAction, selection: JournalSelection) {
        if (selection.size == 0) {
            outgoing.trySend(JournalTransferEvent.Notice(R.string.journal_transfer_empty))
            return
        }
        if (busy || pending != null) return
        when (action) {
            JournalAction.SHARE -> {
                busy = true
                scope.launch {
                    try {
                        val chooser = withContext(Dispatchers.IO) { journalShareChooser(context, selection) }
                        outgoing.send(JournalTransferEvent.Share(chooser))
                    } catch (failure: Exception) {
                        if (failure is CancellationException) throw failure
                        outgoing.send(JournalTransferEvent.Notice(R.string.journal_transfer_prepare_failed))
                    } finally {
                        busy = false
                    }
                }
            }
            JournalAction.SHARE_ZIP -> {
                busy = true
                scope.launch {
                    try {
                        val chooser = withContext(Dispatchers.IO) { cachedJournalArchiveChooser(context, selection) }
                        outgoing.send(JournalTransferEvent.Share(chooser))
                    } catch (failure: Exception) {
                        if (failure is CancellationException) throw failure
                        outgoing.send(JournalTransferEvent.Notice(R.string.journal_transfer_archive_failed))
                    } finally {
                        busy = false
                    }
                }
            }
            JournalAction.SAVE_ZIP -> {
                pending = Pending(selection)
                val name = SimpleDateFormat("'journal-'yyyy-MM-dd-HHmmss'.zip'", Locale.ROOT).format(Date())
                outgoing.trySend(JournalTransferEvent.CreateArchive(name))
            }
            JournalAction.DELETE, JournalAction.TRANSCRIBE -> Unit
        }
    }

    /** Null from the document picker means user cancellation, not an export failure. */
    fun onDestination(uri: Uri?) {
        val request = pending ?: return
        pending = null
        if (uri == null) return
        busy = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) { writeJournalArchive(context, uri, request.selection) }
                outgoing.send(JournalTransferEvent.Notice(R.string.journal_transfer_saved))
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                outgoing.send(JournalTransferEvent.Notice(R.string.journal_transfer_archive_failed))
            } finally {
                busy = false
            }
        }
    }
}

private val JournalSelection.size: Int
    get() = when (this) {
        is JournalSelection.Audio -> entries.size
        is JournalSelection.Text -> entries.size
    }

/** Single transcript retains inline-text behavior for short results. */
internal fun journalShareChooser(context: Context, selection: JournalSelection): Intent = when (selection) {
    is JournalSelection.Audio -> {
        if (selection.entries.size == 1) {
            Intent.createChooser(shareFileIntent(context, selection.entries.single().file, "audio/wav"), null)
        } else {
            val uris = selection.entries.map { item ->
                FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", item.file)
            }
            Intent.createChooser(multipleSendIntent("audio/wav", uris), null)
        }
    }
    is JournalSelection.Text -> {
        if (selection.entries.size == 1) {
            val record = selection.entries.single()
            transcriptShareChooser(context, record.fileName, record.toTranscript())
        } else {
            val uris = JournalArchive.plan(journalArchiveRequests(selection)).map { entry ->
                val file = stagedTextFile(context, (entry.source as ArchiveSource.Text).value)
                FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file, entry.name)
            }
            Intent.createChooser(multipleSendIntent("text/plain", uris), null)
        }
    }
}

/** Read-only URI grant must cover every member, not only EXTRA_STREAM[0]. */
internal fun multipleSendIntent(type: String, uris: List<Uri>): Intent {
    require(uris.isNotEmpty())
    val clip = ClipData.newRawUri("journal", uris.first())
    for (uri in uris.drop(1)) clip.addItem(ClipData.Item(uri))
    return Intent(Intent.ACTION_SEND_MULTIPLE).apply {
        this.type = type
        putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
        clipData = clip
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}

private fun shareZipIntent(uri: Uri): Intent = Intent(Intent.ACTION_SEND).apply {
    type = "application/zip"
    putExtra(Intent.EXTRA_STREAM, uri)
    clipData = ClipData.newRawUri("journal.zip", uri)
    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
}

internal const val SHARED_ARCHIVE_DIRECTORY = "shared_archives"

/** Share ZIP lives only in a narrow private cache path; Save ZIP uses SAF instead. */
internal fun cachedJournalArchiveChooser(context: Context, selection: JournalSelection): Intent {
    val directory = File(context.cacheDir, SHARED_ARCHIVE_DIRECTORY)
    if (!directory.exists() && !directory.mkdirs()) throw IOException("Cannot create archive cache")
    val expiresBefore = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(1)
    directory.listFiles()?.forEach { if (it.isFile && it.lastModified() < expiresBefore) it.delete() }
    val file = File.createTempFile("journal-", ".zip", directory)
    try {
        val entries = JournalArchive.plan(journalArchiveRequests(selection))
        require(entries.isNotEmpty())
        file.outputStream().use { JournalArchive.write(it, entries) }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        return Intent.createChooser(shareZipIntent(uri), null)
    } catch (failure: Exception) {
        file.delete()
        throw failure
    }
}

private fun transcriptText(record: dev.dubr1k.gigaam.core.history.HistoryRecord): String =
    TranscriptExporter.render(record.toTranscript(), ExportFormat.TXT_DIARIZE, record.fileName)

internal fun journalArchiveRequests(selection: JournalSelection): List<ArchiveRequest> = when (selection) {
    is JournalSelection.Audio -> selection.entries.map { item ->
        ArchiveRequest(item.file.name, "wav", ArchiveSource.FileBytes(item.file), "audio")
    }
    is JournalSelection.Text -> selection.entries.map { item ->
        val sourceExtension = item.fileName.substringAfterLast('.', "")
        val stem = JournalArchive.safeStem(item.fileName, sourceExtension, "transcript")
        ArchiveRequest(stem, "txt", ArchiveSource.Text(transcriptText(item)), "transcript")
    }
}

/** No success is emitted until the ZIP stream has finished and closed successfully. */
internal fun writeJournalArchive(context: Context, destination: Uri, selection: JournalSelection) {
    try {
        val entries = JournalArchive.plan(journalArchiveRequests(selection))
        require(entries.isNotEmpty())
        context.contentResolver.openOutputStream(destination, "wt")?.use { out ->
            JournalArchive.write(out, entries)
        } ?: throw IOException("Cannot open archive destination")
    } catch (failure: Exception) {
        // A provider can create the document before it can accept any bytes.
        // Remove a partial document whenever possible; truncation is a fallback
        // for providers that don't implement deleteDocument.
        discardFailedDocument(context, destination)
        throw failure
    }
}

private fun discardFailedDocument(context: Context, uri: Uri) {
    val resolver = context.contentResolver
    val removed = DocumentsContract.isDocumentUri(context, uri) &&
        runCatching { DocumentsContract.deleteDocument(resolver, uri) }.getOrDefault(false)
    if (!removed) {
        val deleted = runCatching { resolver.delete(uri, null, null) > 0 }.getOrDefault(false)
        if (!deleted) runCatching { resolver.openOutputStream(uri, "wt")?.close() }
    }
}

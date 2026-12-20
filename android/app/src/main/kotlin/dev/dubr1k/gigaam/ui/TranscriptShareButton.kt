package dev.dubr1k.gigaam.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import dev.dubr1k.gigaam.R
import dev.dubr1k.gigaam.core.asr.Transcript
import dev.dubr1k.gigaam.core.export.ExportFormat
import dev.dubr1k.gigaam.core.export.TranscriptExporter
import dev.dubr1k.gigaam.share.shareFileIntent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Состояние кнопки «Поделиться»: недоступна, пока готовится файл или текст пуст. */
internal class TranscriptShareAction(val enabled: Boolean, val onClick: () -> Unit)

/**
 * Логика «Поделиться» без вёрстки: экран результата рисует её своим значком,
 * а запасная [TranscriptShareButton] — обычной кнопкой.
 */
@Composable
internal fun rememberTranscriptShare(fileName: String, transcript: Transcript): TranscriptShareAction {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var preparing by remember { mutableStateOf(false) }
    return TranscriptShareAction(enabled = !preparing && !transcript.isEmpty) {
        preparing = true
        scope.launch {
            try {
                val chooser = withContext(Dispatchers.IO) { transcriptShareChooser(context, fileName, transcript) }
                context.startActivity(chooser)
            } catch (_: IOException) {
                Toast.makeText(context, R.string.share_transcript_file_error, Toast.LENGTH_LONG).show()
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(context, R.string.share_transcript_unavailable, Toast.LENGTH_LONG).show()
            } finally {
                preparing = false
            }
        }
    }
}

@Composable
internal fun TranscriptShareButton(fileName: String, transcript: Transcript, modifier: Modifier = Modifier) {
    val share = rememberTranscriptShare(fileName, transcript)
    OutlinedButton(onClick = share.onClick, enabled = share.enabled, modifier = modifier) {
        Text(stringResource(R.string.action_share_transcript))
    }
}

/** Короткий текст можно вставить в сообщение; длинный передаём файлом, не через Binder. */
internal fun transcriptShareChooser(context: Context, fileName: String, transcript: Transcript): Intent {
    val text = TranscriptExporter.render(transcript, ExportFormat.TXT_DIARIZE, fileName)
    return textShareChooser(context, fileName, text)
}

internal fun textShareChooser(context: Context, fileName: String, text: String): Intent {
    val name = File(fileName).name.take(128)
    val send = if (text.length <= 16_384) {
        Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    } else {
        val directory = File(context.cacheDir, "shared_transcripts")
        directory.mkdirs()
        // Не перезаписываем уже выданный URI, даже если у записей совпало имя.
        val expiresBefore = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(1)
        directory.listFiles()?.forEach { if (it.lastModified() < expiresBefore) it.delete() }
        val file = File.createTempFile("transcript-", ".txt", directory)
        file.bufferedWriter().use { it.write(text) }
        val displayName = name.substringBeforeLast('.').ifBlank { "transcript" } + ".txt"
        shareFileIntent(context, file, "text/plain", displayName)
    }
    send.putExtra(Intent.EXTRA_SUBJECT, name)
    return Intent.createChooser(send, null)
}

package dev.dubr1k.gigaam.ui

import android.content.ActivityNotFoundException
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.dubr1k.gigaam.R
import dev.dubr1k.gigaam.audio.TranscriptPlayerController
import dev.dubr1k.gigaam.audio.TranscriptRange
import dev.dubr1k.gigaam.audio.render
import dev.dubr1k.gigaam.audio.save
import dev.dubr1k.gigaam.text.LocalizedError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID

/** Сначала получаем готовый MP4 в кэше. При ошибке кодека в SAF не останется пустого файла. */
@Composable
internal fun rememberVideoClipAction(controller: TranscriptPlayerController, fileName: String): (TranscriptRange) -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var export by remember { mutableStateOf<Job?>(null) }
    var picker by remember { mutableStateOf<CompletableDeferred<Uri?>?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("video/mp4")) { uri ->
        picker?.complete(uri)
    }
    fun notify(message: Int) = Toast.makeText(context, message, Toast.LENGTH_LONG).show()
    if (export != null && picker == null) {
        val cancel = { export?.cancel(); Unit }
        AlertDialog(
            onDismissRequest = cancel,
            text = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    CircularProgressIndicator(Modifier.size(24.dp))
                    Text(stringResource(R.string.video_clip_preparing))
                }
            },
            confirmButton = { TextButton(onClick = cancel) { Text(stringResource(R.string.video_clip_cancel)) } },
        )
    }
    return start@{ range ->
        val clip = controller.videoClip(range) ?: return@start
        if (export != null) return@start
        controller.pauseForExternalEvent()
        export = scope.launch {
            val prepared = File(context.cacheDir, "clip-${UUID.randomUUID()}.mp4")
            try {
                clip.render(context.applicationContext, prepared)
                val result = CompletableDeferred<Uri?>()
                picker = result
                val base = fileName.substringBeforeLast('.').ifBlank { "clip" }
                launcher.launch("${base}_${clip.range.startMs}-${clip.range.endMs}.mp4")
                val destination = result.await() ?: return@launch
                withContext(Dispatchers.IO) { clip.save(context.contentResolver, prepared, destination) }
                notify(R.string.video_clip_saved)
            } catch (error: LocalizedError) {
                notify(error.messageRes)
            } catch (_: IOException) {
                notify(R.string.video_clip_write_failed)
            } catch (_: SecurityException) {
                notify(R.string.video_clip_write_failed)
            } catch (_: ActivityNotFoundException) {
                notify(R.string.video_clip_write_failed)
            } catch (_: IllegalArgumentException) {
                notify(R.string.video_clip_failed)
            } catch (error: IllegalStateException) {
                if (error is CancellationException) throw error
                notify(R.string.video_clip_failed)
            } finally {
                picker = null
                export = null
                prepared.delete()
            }
        }
    }
}

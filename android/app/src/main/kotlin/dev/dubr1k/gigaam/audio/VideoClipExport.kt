package dev.dubr1k.gigaam.audio

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultDecoderFactory
import androidx.media3.transformer.ExoPlayerAssetLoader
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import dev.dubr1k.gigaam.R
import dev.dubr1k.gigaam.text.LocalizedError
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** Transformer декодирует с ближайшего ключевого кадра, а не сдвигает начало реплики на него. */
@androidx.annotation.OptIn(UnstableApi::class)
internal suspend fun VideoClip.render(context: Context, target: File) = withContext(Dispatchers.Main.immediate) {
    val result = CompletableDeferred<ExportResult>()
    val item = MediaItem.Builder().setUri(source)
        .setClippingConfiguration(MediaItem.ClippingConfiguration.Builder()
            .setStartPositionMs(range.startMs).setEndPositionMs(range.endMs).build())
        .build()
    val loader = ExoPlayerAssetLoader.Factory(
        context, DefaultDecoderFactory.Builder(context).build(), Clock.DEFAULT,
        TranscriptMediaSourceFactory(context, audioTrack),
    )
    val transformer = Transformer.Builder(context)
        .setAudioMimeType(MimeTypes.AUDIO_AAC)
        .setVideoMimeType(MimeTypes.VIDEO_H264)
        .setAssetLoaderFactory(loader)
        .addListener(object : Transformer.Listener {
            override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                result.complete(exportResult)
            }

            override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                result.completeExceptionally(LocalizedError(R.string.video_clip_failed, cause = exportException))
            }
        }).build()
    try {
        transformer.start(item, target.absolutePath)
        val output = result.await()
        if (output.videoFrameCount <= 0 || output.audioMimeType == null) {
            throw LocalizedError(R.string.video_clip_failed)
        }
    } finally {
        if (!result.isCompleted) transformer.cancel()
    }
}

/** SAF создаёт новый документ. Даже при возврате псевдонима исходника не открываем его с усечением. */
internal fun VideoClip.save(resolver: ContentResolver, prepared: File, destination: Uri) {
    if (source == destination || destination.scheme != ContentResolver.SCHEME_CONTENT) {
        throw LocalizedError(R.string.video_clip_exists)
    }
    val descriptor = resolver.openFileDescriptor(destination, "rw") ?: throw IOException()
    ParcelFileDescriptor.AutoCloseOutputStream(descriptor).use { output ->
        if (descriptor.statSize != 0L) throw LocalizedError(R.string.video_clip_exists)
        try {
            prepared.inputStream().use { input -> input.copyTo(output, DEFAULT_BUFFER_SIZE * 8) }
        } catch (error: IOException) {
            // Частичный файл нельзя принять за готовый ролик при сбое записи в провайдере.
            try {
                output.channel.truncate(0)
            } catch (rollback: IOException) {
                error.addSuppressed(rollback)
            }
            throw error
        }
    }
}

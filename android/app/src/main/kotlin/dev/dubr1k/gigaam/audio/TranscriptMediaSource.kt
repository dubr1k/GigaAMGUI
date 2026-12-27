@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.dubr1k.gigaam.audio

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.TrackGroup
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.source.WrappingMediaSource
import androidx.media3.exoplayer.upstream.Allocator

/** У обложки (APIC, covr, вложение MKV) нет видеопотока. Миниатюры перемотки тоже не фильм. */
internal fun Format.isVideoStream(): Boolean = sampleMimeType?.startsWith("video/") == true &&
    roleFlags and C.ROLE_FLAG_TRICK_PLAY == 0 && sampleMimeType != "video/mjpeg"

internal fun videoAspect(width: Int, height: Int, pixelRatio: Float, rotation: Int): Float {
    if (width <= 0 || height <= 0) return 16f / 9f
    val aspect = width * pixelRatio / height
    return if (rotation == 90 || rotation == 270) 1f / aspect else aspect
}

/**
 * Локальные файлы — одна группа на поток. Ограничиваем их ДО выбора декодера:
 * ExoPlayer и Transformer иначе независимо выбрали бы язык/битрейт по умолчанию.
 * В счётчик входят и неподдерживаемые дорожки; не подменяем их соседними.
 */
internal fun transcriptTracks(groups: TrackGroupArray, audioTrack: Int): TrackGroupArray {
    var audioIndex = 0
    var video: TrackGroup? = null
    var audio: TrackGroup? = null
    for (index in 0 until groups.length) {
        val group = groups[index]
        when (group.type) {
            C.TRACK_TYPE_AUDIO -> if (++audioIndex == audioTrack) audio = group
            C.TRACK_TYPE_VIDEO -> if (video == null && group.getFormat(0).isVideoStream()) video = group
        }
    }
    return when {
        audio == null -> TrackGroupArray.EMPTY
        video == null -> TrackGroupArray(audio)
        else -> TrackGroupArray(audio, video)
    }
}

internal class TranscriptMediaSourceFactory(
    context: Context,
    private val audioTrack: Int,
    private val source: MediaSource.Factory = DefaultMediaSourceFactory(context),
) : MediaSource.Factory by source {
    override fun createMediaSource(mediaItem: MediaItem): MediaSource =
        object : WrappingMediaSource(source.createMediaSource(mediaItem)) {
            override fun createPeriod(id: MediaSource.MediaPeriodId, allocator: Allocator, startPositionUs: Long): MediaPeriod =
                TranscriptPeriod(super.createPeriod(id, allocator, startPositionUs), audioTrack)

            override fun releasePeriod(mediaPeriod: MediaPeriod) = super.releasePeriod((mediaPeriod as TranscriptPeriod).source)
        }
}

private class TranscriptPeriod(val source: MediaPeriod, private val audioTrack: Int) : MediaPeriod by source, MediaPeriod.Callback {
    private lateinit var parent: MediaPeriod.Callback
    private lateinit var tracks: TrackGroupArray

    override fun prepare(callback: MediaPeriod.Callback, positionUs: Long) {
        parent = callback
        source.prepare(this, positionUs)
    }

    override fun onPrepared(mediaPeriod: MediaPeriod) {
        tracks = transcriptTracks(mediaPeriod.trackGroups, audioTrack)
        parent.onPrepared(this)
    }

    override fun getTrackGroups() = tracks
    override fun onContinueLoadingRequested(source: MediaPeriod) = parent.onContinueLoadingRequested(this)
}

package dev.dubr1k.gigaam.audio

import dev.dubr1k.gigaam.core.media.PcmSpool
import dev.dubr1k.gigaam.core.media.Resampler
import java.io.File
import kotlin.math.abs

/** stdin — открытый файл или канал. Тест использует тот же JNI и приёмник, что и APK. */
fun main(args: Array<String>) {
    check(FfAudio.available)
    val track = args[0].toInt()
    val expected = args[1].toDouble()
    var result = -1
    val clip = try {
        PcmSpool.decode(File("."), Resampler(), 16000, if (expected == -3.0) 10L else Int.MAX_VALUE.toLong()) {
            val (status, chosen) = FfAudio.decodeReportingTrack(0, track, it)
            if (status == 0 && track > 0) check(chosen == track)
            result = status
        }
    } catch (e: PcmSpool.TooLong) {
        check(expected == -3.0)
        println("limit propagated")
        return
    }
    clip.use {
        println("status=$result seconds=${clip.durationSeconds}")
        if (expected < 0) {
            check(result == expected.toInt())
            return
        }
        check(result == 0 && abs(clip.durationSeconds - expected) < 0.1)
        var previous = 0f
        var crossings = 0
        var audible = false
        for (start in 0 until clip.sampleCount step 16000) {
            val window = clip.read(start, start + minOf(16000, clip.sampleCount - start))
            for (value in window) {
                check(value.isFinite())
                if (abs(value) > 0.001f) audible = true
                if (previous <= 0 && value > 0) crossings++
                previous = value
            }
        }
        check(audible)
        if (args.size > 2) check(abs(crossings / clip.durationSeconds - args[2].toInt()) < 4)
    }
}

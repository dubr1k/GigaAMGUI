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
        PcmSpool.decode(File("."), Resampler(), 16000, if (expected == -3.0) 10L else 24000000L) {
            result = FfAudio.decode(0, track, it)
        }
    } catch (e: PcmSpool.TooLong) {
        check(expected == -3.0)
        println("limit propagated")
        return
    }
    println("status=$result seconds=${clip.durationSeconds}")
    if (expected < 0) {
        check(result == expected.toInt())
        return
    }
    check(result == 0 && abs(clip.durationSeconds - expected) < 0.1)
    check(clip.samples.all { it.isFinite() } && clip.samples.any { abs(it) > 0.001f })
    if (args.size > 2) {
        val crossings = (1 until clip.samples.size).count { clip.samples[it - 1] <= 0 && clip.samples[it] > 0 }
        check(abs(crossings / clip.durationSeconds - args[2].toInt()) < 4)
    }
}

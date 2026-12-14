package dev.dubr1k.gigaam

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.widget.FrameLayout
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ru-rRU-xhdpi", application = BackgroundTest.AudioApp::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeckTest {
    @Test fun peaksMoveAndReset() {
        val trace = MicTrace()
        val silent = trace.draw(false)
        trace.append(1f)
        val loud = trace.draw(false)
        assertFalse(loud.sameAs(silent))
        assertFalse(loud.sameAs(trace.draw(true)))
        trace.append(0f)
        assertNotEquals(0, trace.draw(false).getPixel(305, 10))
        trace.reset()
        assertTrue(silent.sameAs(trace.draw(false)))
    }

    @Test fun widgetStatesFit() {
        val app = ApplicationProvider.getApplicationContext<GigaApplication>()
        val parent = FrameLayout(app)
        fun exact(dp: Int) = View.MeasureSpec.makeMeasureSpec(dp * 2, View.MeasureSpec.EXACTLY)
        fun checkDeck(mode: String) {
            for (wide in listOf(false, true)) {
                val view = StudioWidget.render(app, wide).apply(app, parent)
                for (width in if (wide) listOf(250, 332) else listOf(130, 156)) {
                    view.measure(exact(width), exact(if (width == 250 || width == 130) 110 else 148))
                    view.layout(0, 0, view.measuredWidth, view.measuredHeight)
                    val button = view.findViewById<View>(R.id.primary_action)
                    val second = view.findViewById<View>(R.id.second_action)
                    for (child in listOf(button, second, view.findViewById<View>(R.id.status))) {
                        if (child.visibility == View.GONE) continue
                        val bounds = android.graphics.Rect(0, 0, child.width, child.height)
                        (view as android.view.ViewGroup).offsetDescendantRectToMyCoords(child, bounds)
                        assertTrue(android.graphics.Rect(0, 0, view.width, view.height).contains(bounds))
                    }
                    assertTrue(button.width >= 96 && button.height >= 96)
                    if (second.visibility == View.VISIBLE) assertTrue(second.right <= button.left)
                    val status = view.findViewById<android.widget.TextView>(R.id.status)
                    assertEquals(0, status.layout.getEllipsisCount(0))
                    val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                    view.draw(Canvas(bitmap))
                    java.io.File("build/widget-$width-$mode.png").outputStream().use {
                        bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
                    }
                }
            }
        }
        checkDeck("idle")
        app.session.value = "demo"
        app.capturing = true
        app.recording.start()
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(150))
        repeat(32) { app.trace.append(((it * 13) % 17) / 20f) }
        checkDeck("live")
        app.recording.pause(true)
        checkDeck("paused")
        app.recording.cancel()
    }
}

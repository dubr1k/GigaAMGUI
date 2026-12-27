package dev.dubr1k.gigaam.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/**
 * Значки, которых нет в material-icons-core: контуры взяты из Material Icons
 * (Apache 2.0). Полный пакет icons-extended весит десятки мегабайт ради шести
 * картинок — поэтому они описаны здесь.
 */
internal object AppIcons {
    val Mic: ImageVector by lazy {
        icon(
            "Mic",
            "M12,14c1.66,0 2.99,-1.34 2.99,-3L15,5c0,-1.66 -1.34,-3 -3,-3S9,3.34 9,5v6c0,1.66 1.34,3 3,3z" +
                "M17.3,11c0,3 -2.54,5.1 -5.3,5.1S6.7,14 6.7,11L5,11c0,3.41 2.72,6.23 6,6.72L11,21h2v-3.28" +
                "c3.28,-0.48 6,-3.3 6,-6.72h-1.7z",
        )
    }

    val Pause: ImageVector by lazy { icon("Pause", "M6,5h4v14H6zM14,5h4v14h-4z") }
    val FollowPlayback: ImageVector by lazy {
        icon("FollowPlayback", "M11,2h2v2a8,8 0,0 1,7 7h2v2h-2a8,8 0,0 1,-7 7v2h-2v-2a8,8 0,0 1,-7 -7H2v-2h2a8,8 0,0 1,7 -7z" +
            "M12,6a6,6 0,1 0,0 12a6,6 0,1 0,0 -12zM10,8.5l6,3.5l-6,3.5z")
    }
    val Fullscreen: ImageVector by lazy {
        icon("Fullscreen", "M4,4h6v2H6v4H4zM14,4h6v6h-2V6h-4zM4,14h2v4h4v2H4zM18,14h2v6h-6v-2h4z")
    }
    val Resize: ImageVector by lazy {
        icon("Resize", "M4,4h7v2H7.4l9,9L15,16.4l-9,-9V11H4zM20,20h-7v-2h5v-5h2z")
    }
    val PictureInPicture: ImageVector by lazy {
        icon("PictureInPicture", "M2,4h20v16H2zM4,6v12h16V6zM11,11h7v5h-7z")
    }
    val Resume: ImageVector by lazy { icon("Resume", "M7,4L20,12L7,20Z") }
    val Stop: ImageVector by lazy { icon("Stop", "M6,6h12v12H6z") }

    val FolderOpen: ImageVector by lazy {
        icon(
            "FolderOpen",
            "M20,6h-8l-2,-2L4,4c-1.1,0 -1.99,0.9 -1.99,2L2,18c0,1.1 0.9,2 2,2h16c1.1,0 2,-0.9 2,-2L22,8" +
                "c0,-1.1 -0.9,-2 -2,-2zM20,18L4,18L4,8h16v10z",
        )
    }

    val ContentCopy: ImageVector by lazy {
        icon(
            "ContentCopy",
            "M16,1L4,1c-1.1,0 -2,0.9 -2,2v14h2L4,3h12L16,1z" +
                "M19,5L8,5c-1.1,0 -2,0.9 -2,2v14c0,1.1 0.9,2 2,2h11c1.1,0 2,-0.9 2,-2L21,7c0,-1.1 -0.9,-2 -2,-2z" +
                "M19,21L8,21L8,7h11v14z",
        )
    }

    val Download: ImageVector by lazy { icon("Download", "M19,9h-4V3H9v6H5l7,7 7,-7zM5,18v2h14v-2H5z") }

    val Palette: ImageVector by lazy {
        icon(
            "Palette",
            "M12,3c-4.97,0 -9,4.03 -9,9s4.03,9 9,9c0.83,0 1.5,-0.67 1.5,-1.5 0,-0.39 -0.15,-0.74 -0.39,-1.01" +
                "c-0.23,-0.26 -0.38,-0.61 -0.38,-0.99 0,-0.83 0.67,-1.5 1.5,-1.5L16,16c2.76,0 5,-2.24 5,-5" +
                "c0,-4.42 -4.03,-8 -9,-8z" +
                "M6.5,12c-0.83,0 -1.5,-0.67 -1.5,-1.5S5.67,9 6.5,9 8,9.67 8,10.5 7.33,12 6.5,12z" +
                "M9.5,8C8.67,8 8,7.33 8,6.5S8.67,5 9.5,5s1.5,0.67 1.5,1.5S10.33,8 9.5,8z" +
                "M14.5,8c-0.83,0 -1.5,-0.67 -1.5,-1.5S13.67,5 14.5,5s1.5,0.67 1.5,1.5S15.33,8 14.5,8z" +
                "M17.5,12c-0.83,0 -1.5,-0.67 -1.5,-1.5S16.67,9 17.5,9s1.5,0.67 1.5,1.5 -0.67,1.5 -1.5,1.5z",
        )
    }

    /** Микросхема — «модели»: значок экрана загрузки и выбора весов. */
    val Memory: ImageVector by lazy {
        icon(
            "Memory",
            "M15,9H9v6h6V9zM13,13h-2v-2h2v2z" +
                "M21,11V9h-2V7c0,-1.1 -0.9,-2 -2,-2h-2V3h-2v2h-2V3H9v2H7c-1.1,0 -2,0.9 -2,2v2H3v2h2v2H3v2h2v2" +
                "c0,1.1 0.9,2 2,2h2v2h2v-2h2v2h2v-2h2c1.1,0 2,-0.9 2,-2v-2h2v-2h-2v-2H21z" +
                "M17,17H7V7h10V17z",
        )
    }

    private fun icon(name: String, path: String): ImageVector =
        ImageVector.Builder(
            name = name,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).addPath(pathData = addPathNodes(path), fill = SolidColor(Color.Black)).build()
}

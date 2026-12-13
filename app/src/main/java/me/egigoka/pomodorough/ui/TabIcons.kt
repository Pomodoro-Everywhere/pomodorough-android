package me.egigoka.pomodorough.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.DefaultFillType
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/**
 * Inlined Material Outlined tab icons (24dp) so the app does not depend on
 * `material-icons-extended` (~84 MB jar) for five navigation glyphs.
 */
internal object TabIcons {
    val Timer: ImageVector by lazy {
        outlinedIcon(
            name = "Outlined.Timer",
            pathData = "M15 1H9v2h6V1ZM11 14h2V8h-2V14Z" +
                "M19.03 7.39l1.42 -1.42c-0.43 -0.51 -0.9 -0.99 -1.41 -1.41l-1.42 1.42" +
                "C16.07 4.74 14.12 4 12 4c-4.97 0 -9 4.03 -9 9s4.02 9 9 9s9 -4.03 9 -9" +
                "C21 10.88 20.26 8.93 19.03 7.39ZM12 20c-3.87 0 -7 -3.13 -7 -7" +
                "s3.13 -7 7 -7s7 3.13 7 7S15.87 20 12 20Z",
        )
    }

    val Checklist: ImageVector by lazy {
        outlinedIcon(
            name = "Outlined.Checklist",
            pathData = "M22 7h-9v2h9V7ZM22 15h-9v2h9V15Z" +
                "M5.54 11L2 7.46l1.41 -1.41l2.12 2.12l4.24 -4.24l1.41 1.41L5.54 11Z" +
                "M5.54 19L2 15.46l1.41 -1.41l2.12 2.12l4.24 -4.24l1.41 1.41L5.54 19Z",
        )
    }

    val Tune: ImageVector by lazy {
        outlinedIcon(
            name = "Outlined.Tune",
            pathData = "M3 17v2h6v-2L3 17ZM3 5v2h10L13 5L3 5Z" +
                "M13 21v-2h8v-2h-8v-2h-2v6h2ZM7 9v2L3 11v2h4v2h2L9 9L7 9Z" +
                "M21 13v-2L11 11v2h10ZM15 9h2L17 7h4L21 5h-4L17 3h-2v6Z",
        )
    }

    val History: ImageVector by lazy {
        outlinedIcon(
            name = "Outlined.History",
            pathData = "M13 3c-4.97 0 -9 4.03 -9 9L1 12l3.89 3.89l0.07 0.14L9 12L6 12" +
                "c0 -3.87 3.13 -7 7 -7s7 3.13 7 7s-3.13 7 -7 7" +
                "c-1.93 0 -3.68 -0.79 -4.94 -2.06l-1.42 1.42" +
                "C8.27 19.99 10.51 21 13 21c4.97 0 9 -4.03 9 -9s-4.03 -9 -9 -9Z" +
                "M12 8v5l4.25 2.52l0.77 -1.28l-3.52 -2.09L13.5 8Z",
        )
    }

    val Hub: ImageVector by lazy {
        outlinedIcon(
            name = "Outlined.Hub",
            pathData = "M21 6.5c-1.66 0 -3 1.34 -3 3c0 0.07 0 0.14 0.01 0.21l-2.03 0.68" +
                "c-0.64 -1.21 -1.82 -2.09 -3.22 -2.32V5.91C14.04 5.57 15 4.4 15 3" +
                "c0 -1.66 -1.34 -3 -3 -3S9 1.34 9 3c0 1.4 0.96 2.57 2.25 2.91v2.16" +
                "c-1.4 0.23 -2.58 1.11 -3.22 2.32L5.99 9.71C6 9.64 6 9.57 6 9.5" +
                "c0 -1.66 -1.34 -3 -3 -3s-3 1.34 -3 3s1.34 3 3 3" +
                "c1.06 0 1.98 -0.55 2.52 -1.37l2.03 0.68" +
                "c-0.2 1.29 0.17 2.66 1.09 3.69l-1.41 1.77C6.85 17.09 6.44 17 6 17" +
                "c-1.66 0 -3 1.34 -3 3s1.34 3 3 3s3 -1.34 3 -3" +
                "c0 -0.68 -0.22 -1.3 -0.6 -1.8l1.41 -1.77c1.36 0.76 3.02 0.75 4.37 0" +
                "l1.41 1.77C15.22 18.7 15 19.32 15 20c0 1.66 1.34 3 3 3s3 -1.34 3 -3" +
                "s-1.34 -3 -3 -3c-0.44 0 -0.85 0.09 -1.23 0.26l-1.41 -1.77" +
                "c0.93 -1.04 1.29 -2.4 1.09 -3.69l2.03 -0.68" +
                "c0.53 0.82 1.46 1.37 2.52 1.37c1.66 0 3 -1.34 3 -3S22.66 6.5 21 6.5Z" +
                "M3 10.5c-0.55 0 -1 -0.45 -1 -1c0 -0.55 0.45 -1 1 -1s1 0.45 1 1" +
                "C4 10.05 3.55 10.5 3 10.5ZM6 21c-0.55 0 -1 -0.45 -1 -1" +
                "c0 -0.55 0.45 -1 1 -1s1 0.45 1 1C7 20.55 6.55 21 6 21Z" +
                "M11 3c0 -0.55 0.45 -1 1 -1s1 0.45 1 1c0 0.55 -0.45 1 -1 1S11 3.55 11 3Z" +
                "M12 15c-1.38 0 -2.5 -1.12 -2.5 -2.5c0 -1.38 1.12 -2.5 2.5 -2.5" +
                "s2.5 1.12 2.5 2.5C14.5 13.88 13.38 15 12 15Z" +
                "M18 19c0.55 0 1 0.45 1 1c0 0.55 -0.45 1 -1 1s-1 -0.45 -1 -1" +
                "C17 19.45 17.45 19 18 19ZM21 10.5c-0.55 0 -1 -0.45 -1 -1" +
                "c0 -0.55 0.45 -1 1 -1s1 0.45 1 1C22 10.05 21.55 10.5 21 10.5Z",
        )
    }

    private fun outlinedIcon(name: String, pathData: String): ImageVector =
        ImageVector.Builder(
            name = name,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).addPath(
            pathData = addPathNodes(pathData),
            pathFillType = DefaultFillType,
            fill = SolidColor(Color.Black),
            stroke = null,
            strokeLineWidth = 1f,
            strokeLineCap = StrokeCap.Butt,
            strokeLineJoin = StrokeJoin.Bevel,
            strokeLineMiter = 1f,
        ).build()
}

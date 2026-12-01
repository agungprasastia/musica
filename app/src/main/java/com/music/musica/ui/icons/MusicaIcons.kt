package com.music.musica.ui.icons

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Original GPLv3 SF-inspired vector glyph set for Musica's highest-visibility navigation,
 * player transport, and sheet controls. Tuned to a uniform optical stroke weight (`2.0` on a
 * `24×24` grid with rounded caps/joins) so monochrome chrome reads crisp and cohesive.
 */
object MusicaIcons {

    val Home: ImageVector by lazy {
        icon("MusicaHome") {
            path(
                fill = SolidColor(Color.Black),
                pathFillType = PathFillType.NonZero,
            ) {
                moveTo(11.12f, 3.18f)
                curveTo(11.63f, 2.74f, 12.37f, 2.74f, 12.88f, 3.18f)
                lineTo(20.52f, 9.73f)
                curveTo(20.82f, 9.99f, 21.0f, 10.37f, 21.0f, 10.77f)
                verticalLineTo(19.2f)
                curveTo(21.0f, 20.19f, 20.19f, 21.0f, 19.2f, 21.0f)
                horizontalLineTo(15.25f)
                curveTo(14.56f, 21.0f, 14.0f, 20.44f, 14.0f, 19.75f)
                verticalLineTo(15.3f)
                curveTo(14.0f, 14.58f, 13.42f, 14.0f, 12.7f, 14.0f)
                horizontalLineTo(11.3f)
                curveTo(10.58f, 14.0f, 10.0f, 14.58f, 10.0f, 15.3f)
                verticalLineTo(19.75f)
                curveTo(10.0f, 20.44f, 9.44f, 21.0f, 8.75f, 21.0f)
                horizontalLineTo(4.8f)
                curveTo(3.81f, 21.0f, 3.0f, 20.19f, 3.0f, 19.2f)
                verticalLineTo(10.77f)
                curveTo(3.0f, 10.37f, 3.18f, 9.99f, 3.48f, 9.73f)
                close()
            }
        }
    }

    val Explore: ImageVector by lazy {
        icon("MusicaExplore") {
            // Crisp 2×2 rounded squircle grid (Apple Music Browse / New style)
            roundedSquare(3.5f, 3.5f, 7.2f, 2.1f)
            roundedSquare(13.3f, 3.5f, 7.2f, 2.1f)
            roundedSquare(3.5f, 13.3f, 7.2f, 2.1f)
            roundedSquare(13.3f, 13.3f, 7.2f, 2.1f)
        }
    }

    val Mixes: ImageVector by lazy {
        icon("MusicaMixes") {
            // Concentric broadcast waves around central source dot (Apple Music Radio style)
            path(fill = SolidColor(Color.Black)) {
                moveTo(12f, 10.2f)
                arcTo(1.8f, 1.8f, 0f, true, true, 11.99f, 10.2f)
                close()
            }
            // Inner waves
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.05f,
                strokeLineCap = StrokeCap.Round,
            ) {
                moveTo(8.3f, 8.7f)
                curveTo(6.9f, 10.5f, 6.9f, 13.5f, 8.3f, 15.3f)
                moveTo(15.7f, 8.7f)
                curveTo(17.1f, 10.5f, 17.1f, 13.5f, 15.7f, 15.3f)
            }
            // Outer waves
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.05f,
                strokeLineCap = StrokeCap.Round,
            ) {
                moveTo(5.3f, 6.4f)
                curveTo(2.9f, 9.6f, 2.9f, 14.4f, 5.3f, 17.6f)
                moveTo(18.7f, 6.4f)
                curveTo(21.1f, 9.6f, 21.1f, 14.4f, 18.7f, 17.6f)
            }
        }
    }

    val Library: ImageVector by lazy {
        icon("MusicaLibrary") {
            // Layered sleeve stack with music note badge
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(7.2f, 4.2f)
                horizontalLineTo(16.8f)
                moveTo(5.2f, 7.1f)
                horizontalLineTo(18.8f)
            }
            path(
                fill = SolidColor(Color.Black),
                pathFillType = PathFillType.EvenOdd,
            ) {
                // Outer rounded card
                moveTo(5.6f, 9.8f)
                horizontalLineTo(18.4f)
                curveTo(19.84f, 9.8f, 21.0f, 10.96f, 21.0f, 12.4f)
                verticalLineTo(18.4f)
                curveTo(21.0f, 19.84f, 19.84f, 21.0f, 18.4f, 21.0f)
                horizontalLineTo(5.6f)
                curveTo(4.16f, 21.0f, 3.0f, 19.84f, 3.0f, 18.4f)
                verticalLineTo(12.4f)
                curveTo(3.0f, 10.96f, 4.16f, 9.8f, 5.6f, 9.8f)
                close()
                // Cutout eighth note
                moveTo(15.2f, 12.1f)
                lineTo(10.6f, 13.0f)
                verticalLineTo(16.65f)
                curveTo(10.28f, 16.51f, 9.9f, 16.5f, 9.52f, 16.64f)
                curveTo(8.78f, 16.92f, 8.38f, 17.66f, 8.62f, 18.3f)
                curveTo(8.86f, 18.94f, 9.64f, 19.24f, 10.38f, 18.96f)
                curveTo(10.96f, 18.74f, 11.34f, 18.22f, 11.34f, 17.68f)
                verticalLineTo(14.35f)
                lineTo(14.45f, 13.75f)
                verticalLineTo(15.95f)
                curveTo(14.13f, 15.81f, 13.75f, 15.8f, 13.37f, 15.94f)
                curveTo(12.63f, 16.22f, 12.23f, 16.96f, 12.47f, 17.6f)
                curveTo(12.71f, 18.24f, 13.49f, 18.54f, 14.23f, 18.26f)
                curveTo(14.81f, 18.04f, 15.2f, 17.52f, 15.2f, 16.98f)
                close()
            }
        }
    }

    val Search: ImageVector by lazy {
        icon("MusicaSearch") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.25f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(16.8f, 10.8f)
                arcTo(6.0f, 6.0f, 0f, true, true, 4.8f, 10.8f)
                arcTo(6.0f, 6.0f, 0f, true, true, 16.8f, 10.8f)
                close()
                moveTo(15.3f, 15.3f)
                lineTo(20.0f, 20.0f)
            }
        }
    }

    val ChevronBack: ImageVector by lazy {
        icon("MusicaChevronBack") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.3f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(14.8f, 5.4f)
                lineTo(8.2f, 12.0f)
                lineTo(14.8f, 18.6f)
            }
        }
    }

    val ChevronRight: ImageVector by lazy {
        icon("MusicaChevronRight") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.15f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(9.4f, 6.2f)
                lineTo(15.2f, 12.0f)
                lineTo(9.4f, 17.8f)
            }
        }
    }

    val StarFilled: ImageVector by lazy {
        icon("MusicaStarFilled") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(12.0f, 3.1f)
                curveTo(12.35f, 3.1f, 12.67f, 3.31f, 12.81f, 3.63f)
                lineTo(14.86f, 8.26f)
                lineTo(19.90f, 8.74f)
                curveTo(20.66f, 8.81f, 20.97f, 9.75f, 20.40f, 10.26f)
                lineTo(16.60f, 13.61f)
                lineTo(17.71f, 18.56f)
                curveTo(17.88f, 19.31f, 17.07f, 19.90f, 16.41f, 19.51f)
                lineTo(12.0f, 16.92f)
                lineTo(7.59f, 19.51f)
                curveTo(6.93f, 19.90f, 6.12f, 19.31f, 6.29f, 18.56f)
                lineTo(7.40f, 13.61f)
                lineTo(3.60f, 10.26f)
                curveTo(3.03f, 9.75f, 3.34f, 8.81f, 4.10f, 8.74f)
                lineTo(9.14f, 8.26f)
                lineTo(11.19f, 3.63f)
                curveTo(11.33f, 3.31f, 11.65f, 3.1f, 12.0f, 3.1f)
                close()
            }
        }
    }

    val StarOutline: ImageVector by lazy {
        icon("MusicaStarOutline") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12.0f, 3.8f)
                lineTo(14.55f, 9.0f)
                lineTo(20.2f, 9.75f)
                lineTo(16.05f, 13.7f)
                lineTo(17.05f, 19.3f)
                lineTo(12.0f, 16.6f)
                lineTo(6.95f, 19.3f)
                lineTo(7.95f, 13.7f)
                lineTo(3.8f, 9.75f)
                lineTo(9.45f, 9.0f)
                close()
            }
        }
    }

    val MoreHoriz: ImageVector by lazy {
        icon("MusicaMoreHoriz") {
            path(fill = SolidColor(Color.Black)) {
                circlePath(6.0f, 12.0f, 1.85f)
                circlePath(12.0f, 12.0f, 1.85f)
                circlePath(18.0f, 12.0f, 1.85f)
            }
        }
    }

    private fun icon(name: String, block: ImageVector.Builder.() -> Unit): ImageVector =
        ImageVector.Builder(
            name = name,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply(block).build()

    private fun ImageVector.Builder.roundedSquare(x: Float, y: Float, size: Float, r: Float) {
        path(fill = SolidColor(Color.Black)) {
            moveTo(x + r, y)
            lineTo(x + size - r, y)
            quadTo(x + size, y, x + size, y + r)
            lineTo(x + size, y + size - r)
            quadTo(x + size, y + size, x + size - r, y + size)
            lineTo(x + r, y + size)
            quadTo(x, y + size, x, y + size - r)
            lineTo(x, y + r)
            quadTo(x, y, x + r, y)
            close()
        }
    }

    private fun androidx.compose.ui.graphics.vector.PathBuilder.circlePath(cx: Float, cy: Float, r: Float) {
        moveTo(cx + r, cy)
        arcTo(r, r, 0f, true, true, cx - r, cy)
        arcTo(r, r, 0f, true, true, cx + r, cy)
        close()
    }
}

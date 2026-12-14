package com.cinemesh.core.designsystem.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

/**
 * The only spacing values in the app. Everything that needs a gap, a padding or a stack uses
 * one of these seven steps so rhythm is consistent across screens built by different hands.
 */
object Spacing {
    /** 4dp: inside a tight pair, like a dot and its label. */
    val xxs = 4.dp

    /** 8dp: between lines of one block. */
    val xs = 8.dp

    /** 12dp: between related controls. */
    val sm = 12.dp

    /** 16dp: the page gutter. */
    val md = 16.dp

    /** 24dp: between sections. */
    val lg = 24.dp

    /** 32dp: before a new chapter of the screen. */
    val xl = 32.dp

    /** 48dp: breathing room at the top of an empty state. */
    val xxl = 48.dp
}

/** Fixed sizes that are not spacing. */
object Dimens {
    /** A 1dp rule. */
    val hairline = 1.dp

    /** Every tappable thing is at least this big, including small labels. */
    val touchTarget = 48.dp

    /** Narrowest a poster may get before the grid drops a column. */
    val posterMinWidth = 146.dp

    /** Poster proportions: 2:3, the film poster ratio. */
    const val posterAspect = 2f / 3f

    /** Hero card in the continue-watching row. */
    const val heroAspect = 5f / 3f

    /** The resume strip along the bottom edge of a poster. */
    val resumeBarHeight = 3.dp

    /** Availability dot. */
    val dotSize = 8.dp

    /** A sheet never grows past this on a tablet. */
    val sheetMaxWidth = 560.dp

    /** The band of artwork at the top of a title sheet: wide enough to recognise, short enough that
     *  the actions are still on screen without scrolling. */
    val sheetHeroHeight = 176.dp

    /**
     * The navigation bar's own height, above the system inset.
     *
     * Shared because anything that floats above the bar has to clear it: a message drawn at the
     * bottom of the app, not at the bottom of the screen.
     */
    val navHeight = 64.dp
}

/**
 * Motion is restrained on purpose: short crossfades and a gentle press scale, nothing that
 * bounces, nothing that loops, and nothing longer than a fifth of a second so an interrupted
 * gesture never feels like the UI is lagging behind the finger.
 */
object Motion {
    const val pressMs = 110
    const val transitionMs = 180
    const val pressScale = 0.975f
}

/**
 * Corners stay small on purpose: a poster is a printed object, not a bubble. Only sheets get a
 * generous curve.
 */
val CineMeshShapes: Shapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

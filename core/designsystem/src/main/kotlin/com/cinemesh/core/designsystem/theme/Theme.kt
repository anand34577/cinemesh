package com.cinemesh.core.designsystem.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Surface
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp

internal val LocalCineMeshPalette = staticCompositionLocalOf { DarkPalette }

/**
 * What a label means, not what it looks like: `ACCENT` is "this is fine, and it is the one thing
 * worth noticing", `ALERT` is "something is wrong or about to be destroyed". Components map a
 * tone to a fill and a text colour so a red dot is always the same red.
 */
enum class Tone { NEUTRAL, QUIET, ACCENT, ALERT }

/**
 * Entry point for both tokens and the Material layer they drive. `CineMeshTheme.colors` is the
 * extended palette; `MaterialTheme.colorScheme` mirrors the parts Material itself paints.
 */
object CineMeshTheme {

    val colors: CineMeshPalette
        @Composable @ReadOnlyComposable get() = LocalCineMeshPalette.current

    val typography: Typography
        @Composable @ReadOnlyComposable get() = MaterialTheme.typography

    val shapes: Shapes
        @Composable @ReadOnlyComposable get() = MaterialTheme.shapes
}

/** Fill colour for a [Tone], used behind a [com.cinemesh.core.designsystem.component.Pill]. */
@Composable
@ReadOnlyComposable
fun Tone.containerColor(): Color {
    val palette = CineMeshTheme.colors
    return when (this) {
        Tone.NEUTRAL -> palette.surfaceRaised
        Tone.QUIET -> Color.Transparent
        Tone.ACCENT -> palette.accentQuiet
        Tone.ALERT -> palette.alertQuiet
    }
}

/** Text and dot colour for a [Tone], checked against its own container. */
@Composable
@ReadOnlyComposable
fun Tone.contentColor(): Color {
    val palette = CineMeshTheme.colors
    return when (this) {
        Tone.NEUTRAL -> palette.textSecondary
        Tone.QUIET -> palette.textSecondary
        Tone.ACCENT -> palette.accent
        Tone.ALERT -> palette.alert
    }
}

/** Border colour for a [Tone], so a quiet label still has an edge on a light page. */
@Composable
@ReadOnlyComposable
fun Tone.borderColor(): Color {
    val palette = CineMeshTheme.colors
    return when (this) {
        Tone.NEUTRAL -> palette.hairline
        Tone.QUIET -> palette.hairline
        Tone.ACCENT -> palette.accent.copy(alpha = 0.45f)
        Tone.ALERT -> palette.alert.copy(alpha = 0.45f)
    }
}

/**
 * @param darkTheme dark unless the phone says otherwise; the app is dark-first but the light
 *   theme is a real theme, not an afterthought.
 */
@Composable
fun CineMeshTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val palette = if (darkTheme) DarkPalette else LightPalette
    val scheme = if (darkTheme) cinemeshDarkColorScheme(palette) else cinemeshLightColorScheme(palette)
    CompositionLocalProvider(LocalCineMeshPalette provides palette) {
        MaterialTheme(
            colorScheme = scheme,
            typography = CineMeshTypography,
            shapes = CineMeshShapes,
            content = content,
        )
    }
}

/**
 * Wrapper for `@Preview` functions so every preview is painted on the theme's own page colour
 * instead of the IDE's white, and so previews of the light theme are one argument away.
 */
@Composable
fun CineMeshPreview(
    darkTheme: Boolean = true,
    pagePadding: Dp = Spacing.md,
    content: @Composable () -> Unit,
) {
    CineMeshTheme(darkTheme = darkTheme) {
        Surface(color = CineMeshTheme.colors.background) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(pagePadding),
            ) {
                content()
            }
        }
    }
}

package com.cinemesh.core.designsystem.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

/**
 * The whole palette. Ink and paper plus one accent (a muted signal green) and one alert
 * (a warm red). There is deliberately nothing else: no secondary hue, no purple, no gradients
 * outside the generated posters.
 *
 * `textPrimary` on `background` and `textSecondary` on `surface` both clear 4.5:1 in each
 * palette, and `onAccent` / `onAlert` are chosen against their fill rather than against the
 * page, because they only ever sit on top of a filled control.
 */
@Immutable
data class CineMeshPalette(
    val background: Color,
    val surface: Color,
    val surfaceRaised: Color,
    val hairline: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textTertiary: Color,
    /** The brand colour: tangerine. Used flat: CineMesh draws no gradients. */
    val accent: Color,
    /** The other end of the brand gradient: raspberry. */
    val accentDeep: Color,
    val accentQuiet: Color,
    val onAccent: Color,
    /** "Online", "in sync", "shared": a calm green that never competes with the brand. */
    val positive: Color,
    val positiveQuiet: Color,
    val alert: Color,
    val alertQuiet: Color,
    val onAlert: Color,
    val posterInk: Color,
    val scrim: Color,
) {
    /** The signature gradient, raspberry to tangerine. */
}

internal val DarkPalette = CineMeshPalette(
    background = Color(0xFF07080D),
    surface = Color(0xFF10131B),
    surfaceRaised = Color(0xFF181C28),
    hairline = Color(0xFF262B3B),
    textPrimary = Color(0xFFF5F6FA),
    textSecondary = Color(0xFFAAB0C4),
    textTertiary = Color(0xFF737A93),
    accent = Color(0xFFFF7A3D),
    accentDeep = Color(0xFFE8336B),
    accentQuiet = Color(0xFF2B1720),
    onAccent = Color(0xFF1A0E07),
    positive = Color(0xFF34D399),
    positiveQuiet = Color(0xFF0F2A22),
    alert = Color(0xFFFF5A6E),
    alertQuiet = Color(0xFF2E141A),
    onAlert = Color(0xFFFFFFFF),
    posterInk = Color(0xFFF5F6FA),
    scrim = Color(0xC0000000),
)

internal val LightPalette = CineMeshPalette(
    background = Color(0xFFF6F6FA),
    surface = Color(0xFFFFFFFF),
    surfaceRaised = Color(0xFFEEEFF5),
    hairline = Color(0xFFDCDEE8),
    textPrimary = Color(0xFF11131A),
    textSecondary = Color(0xFF4A5066),
    textTertiary = Color(0xFF767C94),
    accent = Color(0xFFF0541E),
    accentDeep = Color(0xFFD41F5A),
    accentQuiet = Color(0xFFFCE7E4),
    onAccent = Color(0xFFFFFFFF),
    positive = Color(0xFF0E9F6E),
    positiveQuiet = Color(0xFFDDF5EC),
    alert = Color(0xFFC81E3A),
    alertQuiet = Color(0xFFFBE3E7),
    onAlert = Color(0xFFFFFFFF),
    posterInk = Color(0xFFF5F6FA),
    scrim = Color(0x99000000),
)

@Immutable
data class PosterDuotone(val top: Color, val bottom: Color, val diagonal: Boolean)

/**
 * Eight two-tone pairs, all of them film-stock colours rather than UI colours. They are close
 * enough to each other to look like one printed set, and different enough that a grid of twelve
 * reads as twelve distinct covers.
 */
internal val PosterDuotones: List<PosterDuotone> = listOf(
    PosterDuotone(Color(0xFF5B2A86), Color(0xFF140B22), diagonal = true),
    PosterDuotone(Color(0xFFB5452F), Color(0xFF1E0C0A), diagonal = false),
    PosterDuotone(Color(0xFF1F6F78), Color(0xFF07171A), diagonal = true),
    PosterDuotone(Color(0xFF9C2F5B), Color(0xFF1C0812), diagonal = false),
    PosterDuotone(Color(0xFF2B4C9B), Color(0xFF0A1028), diagonal = true),
    PosterDuotone(Color(0xFF8A6A1F), Color(0xFF1A1407), diagonal = false),
    PosterDuotone(Color(0xFF2E7D4F), Color(0xFF08180F), diagonal = true),
    PosterDuotone(Color(0xFF6B3FA0), Color(0xFF0F0A1F), diagonal = false),
)

internal fun cinemeshDarkColorScheme(palette: CineMeshPalette): ColorScheme = darkColorScheme(
    primary = palette.accent,
    onPrimary = palette.onAccent,
    primaryContainer = palette.accentQuiet,
    onPrimaryContainer = palette.accent,
    secondary = palette.accentDeep,
    onSecondary = palette.onAccent,
    tertiary = palette.positive,
    background = palette.background,
    onBackground = palette.textPrimary,
    surface = palette.surface,
    onSurface = palette.textPrimary,
    surfaceVariant = palette.surfaceRaised,
    surfaceContainer = palette.surface,
    surfaceContainerHigh = palette.surfaceRaised,
    surfaceContainerHighest = palette.surfaceRaised,
    surfaceContainerLow = palette.surface,
    onSurfaceVariant = palette.textSecondary,
    outline = palette.hairline,
    error = palette.alert,
    onError = palette.onAlert,
    errorContainer = palette.alertQuiet,
    onErrorContainer = palette.alert,
)

internal fun cinemeshLightColorScheme(palette: CineMeshPalette): ColorScheme = lightColorScheme(
    primary = palette.accent,
    onPrimary = palette.onAccent,
    primaryContainer = palette.accentQuiet,
    onPrimaryContainer = palette.accent,
    secondary = palette.accentDeep,
    onSecondary = palette.onAccent,
    tertiary = palette.positive,
    background = palette.background,
    onBackground = palette.textPrimary,
    surface = palette.surface,
    onSurface = palette.textPrimary,
    surfaceVariant = palette.surfaceRaised,
    surfaceContainer = palette.surface,
    surfaceContainerHigh = palette.surfaceRaised,
    surfaceContainerHighest = palette.surfaceRaised,
    surfaceContainerLow = palette.surface,
    onSurfaceVariant = palette.textSecondary,
    outline = palette.hairline,
    error = palette.alert,
    onError = palette.onAlert,
    errorContainer = palette.alertQuiet,
    onErrorContainer = palette.alert,
)

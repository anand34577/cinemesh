package com.cinemesh.core.designsystem.component

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.cinemesh.core.designsystem.theme.CineMeshPreview
import com.cinemesh.core.designsystem.theme.CineMeshTheme
import com.cinemesh.core.designsystem.theme.Dimens
import com.cinemesh.core.designsystem.theme.Motion
import com.cinemesh.core.designsystem.theme.PosterDuotone
import com.cinemesh.core.designsystem.theme.PosterDuotones
import com.cinemesh.core.designsystem.theme.PosterType
import com.cinemesh.core.designsystem.theme.Spacing

/**
 * FNV-1a over the poster key. Deliberately not `String.hashCode`: this number decides a colour
 * that must not move between app versions or between two phones looking at the same title.
 */
internal fun posterSeed(posterKey: String): Int {
    var hash = -2128831035 // 0x811C9DC5
    for (char in posterKey) {
        hash = hash xor char.code
        hash *= 16777619
    }
    return if (hash == Int.MIN_VALUE) 0 else if (hash < 0) -hash else hash
}

/** The tint pair a title always paints with. Same key in, same pair out, forever. */
fun posterDuotone(posterKey: String): PosterDuotone =
    PosterDuotones[posterSeed(posterKey) % PosterDuotones.size]

/** The flat colour a title paints with when it has no frame yet. Same key, same colour. */
fun posterBrush(posterKey: String): Brush {
    val tone = posterDuotone(posterKey)
    // A flat mid-tone of the pair: bright enough to tell titles apart, dark enough for white type.
    return SolidColor(androidx.compose.ui.graphics.lerp(tone.top, tone.bottom, 0.3f))
}

/**
 * The painted surface of a poster: duotone ground, a scrim along the bottom so type stays legible
 * on the lightest tint, and a hairline edge so adjacent cards separate in a dark theme.
 *
 * Exposed so a screen can build a wider card (the continue-watching row) on the same artwork
 * rules instead of inventing a second way to draw a film.
 */
@Composable
fun PosterBackdrop(
    posterKey: String,
    modifier: Modifier = Modifier,
    shape: Shape = MaterialTheme.shapes.small,
    scrimStrength: Float = 0.72f,
    posterPath: String? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier = modifier
            .clip(shape)
            .background(posterBrush(posterKey))
            .border(Dimens.hairline, Color.White.copy(alpha = 0.06f), shape),
    ) {
        val frame by rememberPoster(posterPath)
        frame?.let { bitmap ->
            Image(
                bitmap = bitmap,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.matchParentSize(),
            )
        }
        Box(
            modifier = Modifier
                .matchParentSize()
                .background(
                    Color.Black.copy(alpha = scrimStrength * 0.45f),
                ),
        )
        content()
    }
}

/**
 * A title as a typographic film poster. There is no artwork on a phone that has never extracted
 * a frame, so the poster *is* the type: the title set in serif at the bottom of a duotone field,
 * a tracked line above it carrying the year, and the owner of the file in plain words.
 *
 * @param contentDescription everything a screen reader needs in one sentence, because a poster
 *   built out of shapes and three text nodes reads as noise otherwise.
 * @param resumeFraction 0..1 along the bottom edge, or null when nothing has been started.
 * @param available false draws the warm-red availability dot: this title is only on a phone that
 *   is currently away.
 */
@Composable
fun PosterCard(
    title: String,
    posterKey: String,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    eyebrow: String? = null,
    meta: String? = null,
    available: Boolean = true,
    resumeFraction: Float? = null,
    private: Boolean = false,
    /**
     * The extracted frame's file path, or null when this phone has none yet.
     *
     * Null is the ordinary state on a viewer (a peer's frame is a request away) and the honest state
     * on an owner whose extraction has not run. The duotone is the fallback, not the design: the type
     * is laid out to read on either.
     */
    posterPath: String? = null,
) {
    val palette = CineMeshTheme.colors
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) Motion.pressScale else 1f,
        animationSpec = tween(durationMillis = Motion.pressMs, easing = FastOutSlowInEasing),
        label = "poster-press",
    )
    val showsResume = resumeFraction != null

    Box(
        modifier = modifier
            .aspectRatio(Dimens.posterAspect)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(MaterialTheme.shapes.medium)
            .background(posterBrush(posterKey))
            .border(Dimens.hairline, Color.White.copy(alpha = 0.08f), MaterialTheme.shapes.medium)
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClickLabel = "Open $title",
                onClick = onClick,
            )
            .semantics(mergeDescendants = true) { this.contentDescription = contentDescription },
    ) {
        // Artwork first, duotone second. `Crop` because a 16:9 frame on a 2:3 tile must fill it, and
        // the alternative — letterboxing a frame inside a poster — is a picture in a picture.
        val frame by rememberPoster(posterPath)
        frame?.let { bitmap ->
            Image(
                bitmap = bitmap,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.matchParentSize(),
            )
        }

        // The type sits on its own darkened field rather than on the raw gradient. On a real frame
        // the scrim does the same job for the same reason: a title over a bright sky is unreadable.
        Box(
            modifier = Modifier
                .matchParentSize()
                .background(
                    // Deeper than the duotone needed: a real frame behind the type is a photograph,
                    // and a bright sky under a 12 sp eyebrow is unreadable at the duotone strength.
                    Color.Black.copy(alpha = 0.38f),
                ),
        )

        if (!available) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = Spacing.sm, end = Spacing.sm)
                    .size(Dimens.dotSize)
                    .clip(CircleShape)
                    .background(palette.textTertiary)
                    .border(Dimens.hairline, Color.Black.copy(alpha = 0.45f), CircleShape),
            )
        }

        // The one thing on this card a peer can never see: the title is on this phone only. Top-start,
        // because the offline dot owns top-end and the resume bar owns the bottom edge.
        if (private) {
            Text(
                text = "PRIVATE",
                style = PosterType.eyebrow,
                color = palette.posterInk.copy(alpha = 0.92f),
                maxLines = 1,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(top = Spacing.sm, start = Spacing.sm)
                    .background(Color.Black.copy(alpha = 0.55f), androidx.compose.foundation.shape.RoundedCornerShape(50))
                    .border(
                        Dimens.hairline,
                        palette.posterInk.copy(alpha = 0.22f),
                        androidx.compose.foundation.shape.RoundedCornerShape(50),
                    )
                    .padding(horizontal = Spacing.xs, vertical = Spacing.xxs),
            )
        }

        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .padding(
                    start = Spacing.sm,
                    end = Spacing.sm,
                    top = Spacing.xl,
                    bottom = if (showsResume) Spacing.sm + Dimens.resumeBarHeight else Spacing.sm,
                ),
        ) {
            if (eyebrow != null) {
                Text(
                    text = eyebrow.uppercase(),
                    style = PosterType.eyebrow,
                    color = palette.posterInk.copy(alpha = 0.72f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(Spacing.xxs))
            }
            Text(
                text = title,
                style = PosterType.title,
                color = palette.posterInk,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            if (meta != null) {
                Spacer(Modifier.height(Spacing.xxs))
                Text(
                    text = meta,
                    style = PosterType.meta,
                    color = palette.posterInk.copy(alpha = 0.68f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        if (resumeFraction != null) {
            ResumeBar(
                fraction = resumeFraction,
                modifier = Modifier.align(Alignment.BottomCenter),
                trackColor = Color.Black.copy(alpha = 0.45f),
                fillColor = palette.accent,
            )
        }
    }
}

@Preview(name = "Poster card")
@Composable
private fun PosterCardPreview() {
    CineMeshPreview {
        PosterCard(
            title = "The Lamplighter's Daughter",
            posterKey = "the-lamplighter",
            contentDescription = "The Lamplighter's Daughter, 2013, on Priya's Fold, available",
            eyebrow = "2013 · 1h 48m",
            meta = "Priya's Fold",
            resumeFraction = 0.34f,
            onClick = {},
            modifier = Modifier.width(160.dp),
        )
    }
}

@Preview(name = "Poster card, unavailable")
@Composable
private fun PosterCardOfflinePreview() {
    CineMeshPreview {
        PosterCard(
            title = "Nightfall Protocol",
            posterKey = "nightfall",
            contentDescription = "Nightfall Protocol, 2021, on Jonah's S22, offline",
            eyebrow = "2021 · 2h 12m",
            meta = "Jonah's S22",
            available = false,
            onClick = {},
            modifier = Modifier.width(160.dp),
        )
    }
}

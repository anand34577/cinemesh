package com.cinemesh.core.designsystem.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridItemScope
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.cinemesh.core.designsystem.theme.CineMeshPreview
import com.cinemesh.core.designsystem.theme.Dimens
import com.cinemesh.core.designsystem.theme.Spacing

/**
 * One poster as the grid needs it. The grid takes painted data, not a domain model, so the design
 * system stays independent of where titles come from.
 *
 * @param key stable identity for the lazy item: a title must not lose its place because a resume
 *   position arrived while the user was scrolling.
 */
@Immutable
data class PosterData(
    val key: String,
    val title: String,
    val posterKey: String,
    val contentDescription: String,
    val eyebrow: String? = null,
    val meta: String? = null,
    val available: Boolean = true,
    val resumeFraction: Float? = null,
    /** True when nobody else can see this title: the card says so, quietly, where the owner looks. */
    val private: Boolean = false,
    /** The extracted frame on disk, or null while there is none: the card falls back to duotone. */
    val posterPath: String? = null,
)

/**
 * Adaptive poster grid: as many columns as fit at [minColumnWidth], never a stretched card.
 *
 * @param header full-width content above the posters. Search, filters and an empty state belong
 *   there so the page scrolls as one surface instead of a grid pinned under a frozen header.
 * @param footer full-width content after the last poster: the active-rooms card on Home.
 */
@Composable
fun PosterGrid(
    items: List<PosterData>,
    onItemClick: (PosterData) -> Unit,
    modifier: Modifier = Modifier,
    minColumnWidth: Dp = Dimens.posterMinWidth,
    contentPadding: PaddingValues = PaddingValues(start = Spacing.md, end = Spacing.md, bottom = Spacing.lg),
    verticalArrangement: Arrangement.Vertical = Arrangement.spacedBy(Spacing.md),
    horizontalArrangement: Arrangement.Horizontal = Arrangement.spacedBy(Spacing.sm),
    header: (LazyGridScope.() -> Unit)? = null,
    footer: (LazyGridScope.() -> Unit)? = null,
) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = minColumnWidth),
        modifier = modifier,
        contentPadding = contentPadding,
        verticalArrangement = verticalArrangement,
        horizontalArrangement = horizontalArrangement,
    ) {
        header?.invoke(this)
        items(items = items, key = { poster -> poster.key }) { poster ->
            PosterCard(
                title = poster.title,
                posterKey = poster.posterKey,
                contentDescription = poster.contentDescription,
                eyebrow = poster.eyebrow,
                meta = poster.meta,
                available = poster.available,
                resumeFraction = poster.resumeFraction,
                private = poster.private,
                posterPath = poster.posterPath,
                onClick = { onItemClick(poster) },
            )
        }
        footer?.invoke(this)
    }
}

/** A grid item that spans every column: section headers, hero rows, empty states, room cards. */
fun LazyGridScope.fullSpanItem(
    key: Any? = null,
    content: @Composable LazyGridItemScope.() -> Unit,
) {
    item(key = key, span = { GridItemSpan(maxLineSpan) }, content = content)
}

@Preview(name = "Poster grid, twelve", heightDp = 900)
@Composable
private fun PosterGridPreview() {
    CineMeshPreview(pagePadding = 0.dp) {
        PosterGrid(
            items = demoPosters,
            onItemClick = {},
            contentPadding = PaddingValues(start = Spacing.md, end = Spacing.md, top = Spacing.md, bottom = Spacing.lg),
            header = {
                fullSpanItem(key = "header") {
                    SectionHeader(
                        title = "Recently added",
                        supporting = "12 titles across 3 phones",
                        actionLabel = "See all",
                        onAction = {},
                        modifier = Modifier.padding(bottom = Spacing.md),
                    )
                }
            },
        )
    }
}

@Preview(name = "Poster grid, wide", widthDp = 720, heightDp = 700)
@Composable
private fun PosterGridWidePreview() {
    CineMeshPreview(pagePadding = 0.dp) {
        PosterGrid(items = demoPosters, onItemClick = {})
    }
}

/** Twelve plausible covers, which is the number the grid has to look deliberate at. */
internal val demoPosters: List<PosterData> = listOf(
    "The Salt Road" to 2019,
    "Nightfall Protocol" to 2021,
    "A Quiet Cartography" to 2016,
    "Halcyon Drift" to 2023,
    "The Lamplighter's Daughter" to 2013,
    "Grain & Ember" to 2020,
    "Tidewater" to 2022,
    "Second Signal" to 2024,
    "Paper Harbour" to 2018,
    "The Long Field" to 2011,
    "Ash & Orchard" to 2017,
    "Nine Windows" to 2015,
).mapIndexed { index, (title, year) ->
    PosterData(
        key = "poster-$index",
        title = title,
        posterKey = title,
        contentDescription = "$title, $year",
        eyebrow = "$year",
        meta = when (index % 3) {
            0 -> "Mira's Pixel"
            1 -> "This phone"
            else -> "Jonah's S22"
        },
        available = index % 4 != 3,
        resumeFraction = if (index % 5 == 0) 0.28f else null,
    )
}

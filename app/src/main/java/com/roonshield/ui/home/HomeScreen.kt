package com.roonshield.ui.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import com.roonshield.ui.RoonViewModel
import com.roonshield.ui.browse.LibraryBrowser
import com.roonshield.ui.browse.LibraryStyle
import com.roonshield.ui.browse.rememberLibraryStyle

/**
 * Home = today's daily sample of local-library albums, drillable. It opens as a shelf of records
 * seen spine-on, fanning open around the selected one; the header's Shelf / Crate / Grid toggle
 * switches to the crate or the 4-per-row grid, and the choice is remembered.
 */
@Composable
fun HomeScreen(
    viewModel: RoonViewModel,
    modifier: Modifier = Modifier,
) {
    val choices = remember { listOf(LibraryStyle.Shelf, LibraryStyle.Crate, LibraryStyle.Grid) }
    val (style, setStyle) = rememberLibraryStyle(viewModel, "home", LibraryStyle.Shelf, choices)
    LibraryBrowser(
        viewModel = viewModel,
        sessionKey = "home",
        rootHierarchy = "albums",
        rootTitle = "Today's Albums",
        style = style,
        modifier = modifier,
        randomSample = true,
        sampleSize = 48,
        rootColumns = 4,
        styleChoices = choices,
        onStyle = setStyle,
    )
}

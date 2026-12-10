package com.roonshield.ui.components

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged

/**
 * The nav rail's entry point, for a screen that wants ◀ at its left edge to land there for
 * certain. Geometric focus search alone can pick the footer's album thumbnail instead, which sits
 * a few dp further left than the content. Null outside the main scaffold.
 */
val LocalNavRailFocus = staticCompositionLocalOf<FocusRequester?> { null }

/**
 * Set by a screen while it wants the whole page to itself (a record held up large on the shelf):
 * the main scaffold puts away what it draws around the screen - the now-playing pill and the
 * menu's handle - for as long as it is true. Null outside the main scaffold.
 */
val LocalImmersive = staticCompositionLocalOf<androidx.compose.runtime.MutableState<Boolean>?> { null }

/** Convenience: report just the boolean focus state of this node. */
fun Modifier.onFocusState(onChange: (Boolean) -> Unit): Modifier =
    this.onFocusChanged { onChange(it.isFocused) }

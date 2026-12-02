package com.roonshield.ui.browse

import com.roonshield.roon.model.BrowseItem
import java.text.Normalizer

/** A run of records filed behind one divider tab; [start] is the index of its first record. */
data class CrateSection(val letter: String, val start: Int)

private val COMBINING_MARKS = Regex("\\p{Mn}+")

/** The name a record shop files under: accents folded, leading punctuation and a leading "The"
 *  dropped — so The Band sits in B and Ólafur Arnalds in O. */
fun filingName(name: String): String {
    val folded = Normalizer.normalize(name, Normalizer.Form.NFD).replace(COMBINING_MARKS, "")
    val bare = folded.dropWhile { !it.isLetterOrDigit() }
    return if (bare.length > 4 && bare.startsWith("the ", ignoreCase = true)) bare.substring(4).trimStart() else bare
}

/** The divider a name sits behind: its first letter, or "#" for digits, symbols and blanks. */
fun dividerLetter(filed: String): String {
    val c = filed.firstOrNull()
    return if (c != null && c.isLetter()) c.uppercaseChar().toString() else "#"
}

/** What a record is filed under for a sort mode; null when the order isn't alphabetical. */
private fun filedUnder(item: BrowseItem, mode: SortMode): String? = when (mode) {
    SortMode.Default -> filingName(item.subtitle?.takeIf { it.isNotBlank() } ?: item.title.orEmpty())
    SortMode.NameAsc, SortMode.NameDesc -> item.title.orEmpty()
    SortMode.SubtitleAsc, SortMode.SubtitleDesc -> item.subtitle.orEmpty()
    SortMode.Reverse, SortMode.Shuffle -> null
}

/** The order records stand in the crate. Unsorted, a crate is filed the way a shop files it — by
 *  artist, then title; an explicit sort mode behaves exactly as it does in the grid. */
fun crateOrder(items: List<BrowseItem>, mode: SortMode, seed: Int): List<BrowseItem> =
    if (mode != SortMode.Default) applySort(items, mode, seed)
    else items.sortedWith(
        compareBy<BrowseItem, String>(NaturalKeyComparator) { filedUnder(it, mode).orEmpty() }
            .thenBy(NaturalKeyComparator) { it.title.orEmpty() },
    )

/** Divider sections for an already-ordered crate: one per run of records sharing a letter. Empty
 *  when the order isn't alphabetical (shuffle, reverse), where dividers would mean nothing. */
fun crateSections(items: List<BrowseItem>, mode: SortMode): List<CrateSection> {
    val sections = ArrayList<CrateSection>()
    items.forEachIndexed { index, item ->
        val letter = dividerLetter(filedUnder(item, mode) ?: return emptyList())
        if (sections.lastOrNull()?.letter != letter) sections += CrateSection(letter, index)
    }
    return sections
}

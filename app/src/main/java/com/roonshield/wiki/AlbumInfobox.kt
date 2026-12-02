package com.roonshield.wiki

/**
 * Reads the `{{Infobox album}}` at the top of an album's Wikipedia article — the box of release
 * facts on the right of the page. It is hand-maintained and reviewed, which makes it a far better
 * source for a release date or a label than Wikidata's claims (those mix in reissues and are often
 * simply wrong). Everything here is pure text handling; tested.
 */
object AlbumInfobox {

    private val boxStart = Regex("(?i)\\{\\{\\s*Infobox album")
    private val comments = Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL)
    private val refs = Regex("(?i)<ref[^>]*/>|<ref[^>]*>.*?</ref>", RegexOption.DOT_MATCHES_ALL)
    // Every bracket and brace is escaped: Android's regex engine (ICU) rejects the bare closing
    // ones that the desktop JVM, where the unit tests run, lets through.
    private val link = Regex("\\[\\[([^\\]|]*)(?:\\|([^\\]]*))?\\]\\]")
    private val innermostTemplate = Regex("\\{\\{([^\\{\\}]*)\\}\\}")
    private val smallPrint = Regex("(?i)<small>.*?</small>", RegexOption.DOT_MATCHES_ALL)
    private val lineBreak = Regex("(?i)<br\\s*/?>")
    private val tag = Regex("<[^>]+>")
    private val year = Regex("\\b(?:1[5-9]|20)\\d{2}\\b")
    private val clock = Regex("\\d+:\\d{2}(?::\\d{2})?")

    private val months = listOf(
        "January", "February", "March", "April", "May", "June",
        "July", "August", "September", "October", "November", "December",
    )
    private val dateTemplates = setOf("start date", "start date and age", "release date", "release date and age", "startdate")
    private val listTemplates = setOf(
        "hlist", "flatlist", "flat list", "plainlist", "plain list", "ubl", "ublist", "unbulleted list",
        "bulleted list", "cslist", "collapsible list",
    )
    private val wrapperTemplates = setOf("nowrap", "nobr", "nobreak", "noitalic", "no italic")

    /** Field name -> raw wikitext value of the page's album infobox (empty when it has none).
     *  Only the box's own fields: nested templates such as `{{Singles}}` keep theirs. */
    fun fields(wikitext: String): Map<String, String> {
        val text = refs.replace(comments.replace(wikitext, ""), "")
        val start = boxStart.find(text) ?: return emptyMap()
        val parts = ArrayList<String>()
        val part = StringBuilder()
        var templates = 1
        var links = 0
        var i = start.range.last + 1
        while (i < text.length && templates > 0) {
            when {
                text.startsWith("{{", i) -> { templates++; part.append("{{"); i += 2 }
                text.startsWith("}}", i) -> { templates--; if (templates > 0) part.append("}}"); i += 2 }
                text.startsWith("[[", i) -> { links++; part.append("[["); i += 2 }
                text.startsWith("]]", i) -> { links = (links - 1).coerceAtLeast(0); part.append("]]"); i += 2 }
                text[i] == '|' && templates == 1 && links == 0 -> { parts += part.toString(); part.clear(); i++ }
                else -> { part.append(text[i]); i++ }
            }
        }
        parts += part.toString()
        return parts.mapNotNull { field ->
            val eq = field.indexOf('=')
            if (eq <= 0) null else field.substring(0, eq).trim().lowercase() to field.substring(eq + 1).trim()
        }.filter { it.second.isNotEmpty() }.toMap()
    }

    /** A field's value as plain-text items: one per bullet, list-template entry or line break. */
    fun items(raw: String?): List<String> = plain(raw.orEmpty().let { link.replace(it) { m -> m.groupValues[2].ifEmpty { m.groupValues[1] } } })

    /** The names a field links to (`[[Shelter Records|Shelter]]` -> "Shelter"), which is the field
     *  without its small print — country prefixes, catalogue numbers. Falls back to [items] when
     *  nothing is linked. */
    fun names(raw: String?): List<String> {
        val linked = link.findAll(raw.orEmpty()).map { it.groupValues[2].ifEmpty { it.groupValues[1] }.trim() }
            .filter { it.isNotEmpty() }.distinct().toList()
        return linked.ifEmpty { items(raw) }
    }

    /** A release date as written, provided it holds a year: "4 February 1977", "March 1964", "1960". */
    fun date(raw: String?): String? {
        val first = items(raw).firstOrNull() ?: return null
        val found = year.find(first) ?: return null
        return if (first.length <= 40) first else found.value
    }

    /** A running time: "39:03", "1:06:07". */
    fun length(raw: String?): String? = items(raw).firstNotNullOfOrNull { clock.find(it)?.value }

    private fun plain(linkless: String): List<String> {
        var s = linkless
        // Templates nest ({{nowrap|… {{nbsp}} …}}), so expand from the inside out.
        for (pass in 0 until 8) {
            val next = innermostTemplate.replace(s) { expand(it.groupValues[1]) }
            if (next == s) break
            s = next
        }
        s = lineBreak.replace(smallPrint.replace(s, ""), "\n")
        s = tag.replace(s, "").replace("'''", "").replace("''", "")
            .replace("&nbsp;", " ").replace("&ndash;", "–").replace("&amp;", "&")
        return s.split('\n')
            .map { it.trim().trimStart('*', '#', ':').trim().trimEnd(',').trim() }
            .filter { it.isNotEmpty() }
    }

    /** What a template stands for in running text; unknown ones (footnotes, flags) vanish. */
    private fun expand(body: String): String {
        val parts = body.split('|')
        val name = parts[0].trim().lowercase()
        val args = parts.drop(1)
        val named = args.filter { '=' in it }.associate { it.substringBefore('=').trim().lowercase() to it.substringAfter('=').trim() }
        val positional = args.filter { '=' !in it }.map { it.trim() }
        return when (name) {
            in dateTemplates -> writtenDate(positional.mapNotNull { it.toIntOrNull() }, dayFirst = named["df"]?.lowercase() in setOf("y", "yes", "1", "true"))
            in listTemplates -> positional.joinToString("\n")
            in wrapperTemplates -> positional.firstOrNull().orEmpty()
            "lang", "transliteration", "transl" -> positional.lastOrNull().orEmpty()
            "duration" -> duration(named, positional)
            "nbsp", "spaces" -> " "
            "snd", "spaced ndash" -> " – "
            "ndash" -> "–"
            else -> ""
        }
    }

    private fun writtenDate(ymd: List<Int>, dayFirst: Boolean): String {
        val y = ymd.getOrNull(0) ?: return ""
        val month = ymd.getOrNull(1)?.let { months.getOrNull(it - 1) } ?: return y.toString()
        val d = ymd.getOrNull(2)?.takeIf { it > 0 } ?: return "$month $y"
        return if (dayFirst) "$d $month $y" else "$month $d, $y"
    }

    private fun duration(named: Map<String, String>, positional: List<String>): String {
        val h = named["h"]?.toIntOrNull() ?: 0
        val m = named["m"]?.toIntOrNull()
        val s = named["s"]?.toDoubleOrNull()?.toInt() ?: 0
        return when {
            m == null && h == 0 -> positional.firstOrNull().orEmpty()
            h > 0 -> "%d:%02d:%02d".format(h, m ?: 0, s)
            else -> "%d:%02d".format(m, s)
        }
    }
}

package org.beyondmaps.core

/** How a place is named in what the assistant asks of the app, before it is found. */
sealed interface Reference {
    /** Where the person is. */
    data object Here : Reference

    /** What the map shows. */
    data object Shown : Reference
    data object Home : Reference
    data object Work : Reference
    data class At(val at: LatLon) : Reference

    /** The [index]th place of the last search, from 1. */
    data class Result(val index: Int) : Reference
    data class Named(val text: String) : Reference

    companion object {
        /** The words for each, in English and French, as the assistant writes them: it translates "here" as often as not. */
        fun of(text: String?): Reference {
            val t = text?.trim().orEmpty()
            if (t.isEmpty()) return Here
            val f = t.folded()
            return when {
                f in HERE -> Here
                f in MAP -> Shown
                f in HOME -> Home
                f in WORK -> Work
                else -> LatLon.parse(t)?.let { At(it) }
                    ?: Regex("""^(?:#|n°|no\.?|result|résultat|resultat|lieu|place)\s*(\d{1,2})$""", RegexOption.IGNORE_CASE).find(t)?.let { Result(it.groupValues[1].toInt()) }
                    ?: Named(t)
            }
        }

        private val HERE = setOf("here", "ici", "me", "moi", "my position", "ma position", "current position", "position actuelle", "my location", "current location", "where i am", "ou je suis", "near me", "pres de moi", "autour de moi")
        private val MAP = setOf("map", "carte", "the map", "la carte", "on the map", "sur la carte", "shown", "what the map shows")
        private val HOME = setOf("home", "maison", "chez moi", "my home", "ma maison", "domicile", "at home", "a la maison")
        private val WORK = setOf("work", "travail", "boulot", "bureau", "office", "my work", "mon travail", "mon boulot", "au travail", "au boulot")
    }
}

/** What is typed in the search reads as a question for the assistant rather than as a name. */
object Questions {
    fun like(text: String): Boolean {
        val t = text.trim()
        if (t.endsWith("?")) return true
        val words = t.folded().split(' ').filter { it.isNotEmpty() }
        return words.size >= 5 || words.size >= 2 && words.first() in START
    }

    private val START = setOf(
        "comment", "ou", "quel", "quelle", "quels", "quelles", "quand", "combien", "pourquoi", "est", "trouve", "trouvemoi", "montre", "montremoi", "emmene", "je", "j", "dis", "raconte",
        "how", "where", "what", "which", "when", "why", "is", "are", "can", "could", "find", "show", "take", "should", "tell",
    )
}

/** What the assistant writes, read as text with a little markdown: bold, lists and headings; the rest stays as it is. */
object Prose {
    data class Part(val text: String, val bold: Boolean)

    /** A line, with its list mark: `•`, `2.`, or none. A heading is a line in bold. */
    data class Line(val parts: List<Part>, val mark: String?)

    fun read(text: String): List<Line> = text.trim().lines().map { raw ->
        val bullet = Regex("""^\s*[-*•]\s+(.*)$""").find(raw)
        val number = Regex("""^\s*(\d{1,2})[.)]\s+(.*)$""").find(raw)
        val heading = Regex("""^\s*#{1,6}\s+(.*)$""").find(raw)
        when {
            bullet != null -> Line(parts(bullet.groupValues[1]), "•")
            number != null -> Line(parts(number.groupValues[2]), "${number.groupValues[1]}.")
            heading != null -> Line(listOf(Part(plain(heading.groupValues[1]), true)), null)
            else -> Line(parts(raw), null)
        }
    }

    /** Pieces in bold between `**`, the others as they are, without the marks of italics and code. */
    private fun parts(s: String): List<Part> = s.split("**").mapIndexedNotNull { i, piece -> plain(piece).takeIf { it.isNotEmpty() }?.let { Part(it, i % 2 == 1) } }

    private fun plain(s: String) = s.replace("`", "").replace(Regex("""(?<![\w*])[*_]([^*_\n]+)[*_](?![\w*])"""), "$1")
}

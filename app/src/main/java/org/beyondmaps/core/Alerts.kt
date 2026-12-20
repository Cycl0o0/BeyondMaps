package org.beyondmaps.core

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import kotlin.math.abs

/** A message of a network about a line or a stop: works, a strike, a stop that is moved. */
data class Alert(
    val title: String,
    val text: String,
    /** What it does and why, in the words of GTFS: `NO_SERVICE`, `STRIKE`… Most networks leave them vague. */
    val effect: String? = null,
    val cause: String? = null,
    /** When it changes something; empty: for as long as it is said. A missing end is open. */
    val periods: List<Period> = emptyList(),
    val url: String? = null,
) {
    data class Period(val from: Instant?, val to: Instant?)
}

/** How a message bears on a ride. */
enum class Concern {
    /** It changes the ride. */
    Here,

    /** It will, at another time. */
    Later,

    /** It is about another part of the line, or only good to know. */
    Aside,
}

/** A message, and what it is to the person. */
data class Told(val alert: Alert, val concern: Concern)

/**
 * Sorts the messages of the networks. One line has ten of them on an ordinary evening, about markets, lifts and stops at
 * its other end: what changes the ride has to be told from the rest. Their codes do not say it, their words do.
 */
object Alerts {
    /** A ride, as far as a message can be about it. */
    class Ride(stops: List<String>, val headsign: String?, val from: Instant, val to: Instant) {
        /** Names too short or too common would be found everywhere. */
        val names: List<String> = stops.map { it.folded() }.filter { it.length >= 4 && it !in COMMON }.distinct()
    }

    /** What [alerts] are to a ride, those that change it first. Said twice, they are kept once; over, they are left out. */
    fun sort(alerts: List<Alert>, ride: Ride, zone: ZoneId = ZoneId.systemDefault()): List<Told> =
        alerts.distinctBy { it.title to it.text }.mapNotNull { a -> concern(a, ride, zone)?.let { Told(a, it) } }
            .sortedWith(compareBy({ it.concern }, { -(it.alert.periods.mapNotNull { p -> p.from }.minOrNull()?.epochSecond ?: 0) }))

    /** Null when it is over. */
    fun concern(a: Alert, ride: Ride, zone: ZoneId = ZoneId.systemDefault()): Concern? {
        if (a.periods.isNotEmpty() && a.periods.none { (it.from == null || it.from < ride.to) && (it.to == null || it.to > ride.from) })
            return if (a.periods.any { it.from != null && it.from >= ride.to }) Concern.Later else null
        val day = ride.from.atZone(zone).toLocalDate()
        // Networks give a message its period from the day they write it: the day it is about is in its words.
        val title = a.title.folded()
        val begins = starts(a.title, day, inTitle = true).ifEmpty { starts(a.text, day, inTitle = false) }
        if (begins.isNotEmpty() && begins.all { it > day }) return Concern.Later
        weekdays(a, title).let { days -> if (days.isNotEmpty() && day.dayOfWeek !in days) return Concern.Aside }

        // Vehicles run all the same.
        if (LIFTS.containsMatchIn(title)) return Concern.Aside
        val said = said(a.text, ride.headsign) ?: return if (STRIKE.containsMatchIn(title)) Concern.Here else Concern.Aside
        val all = " $title ${said.folded()} "
        val general = GENERAL.containsMatchIn(all)
        val named = ride.names.any { " $it " in all }
        // A strike is felt all along the line, unless it is said between which stops.
        if (STRIKE.containsMatchIn(all)) return if (named || !BETWEEN.containsMatchIn(all)) Concern.Here else Concern.Aside
        return when {
            named && (general || LOCAL.containsMatchIn(all)) -> Concern.Here
            PLACED.containsMatchIn(all) -> Concern.Aside
            general || a.effect == "NO_SERVICE" || a.effect == "SIGNIFICANT_DELAYS" -> Concern.Here
            else -> Concern.Aside
        }
    }

    /** What is said of the way one goes: `Direction Gare :` holds for the lines after it, `en direction de Gare` for its sentence. Null when all of it is about the other way. */
    private fun said(text: String, headsign: String?): String? {
        if (headsign == null) return DIRECTION.replace(text, " ")
        var ours = true
        // Whether ways are named at all, and ours among them.
        var told = false
        var found = false
        val out = StringBuilder()
        for (line in text.lines()) {
            val head = HEAD.matchEntire(line)
            if (head != null) {
                told = true
                ours = same(head.groupValues[1], headsign)
                found = found || ours
                continue
            }
            for (sentence in SENTENCE.split(line)) {
                val ways = DIRECTION.findAll(sentence).map { it.groupValues[1] }.toList()
                val mine = ways.any { same(it, headsign) }
                told = told || ways.isNotEmpty()
                found = found || mine
                if (ways.isEmpty() && ours || mine) out.append(DIRECTION.replace(sentence, " ")).append(". ")
            }
        }
        return if (told && !found) null else out.toString()
    }

    private fun same(a: String, b: String): Boolean {
        fun words(t: String) = t.folded().split(' ').filter { it.length > 2 && it !in PLAIN }.toSet()
        val x = words(a)
        val y = words(b)
        return if (x.isEmpty() || y.isEmpty()) a.folded() == b.folded() else x.any { it in y }
    }

    /** The days a text says something begins on: `du lundi 21 décembre`, `le 19/12`. Its end alone is not one of them. */
    private fun starts(text: String, near: LocalDate, inTitle: Boolean): List<LocalDate> {
        val found = ArrayList<LocalDate>()
        for (m in DATE.findAll(text.lowercase(Locale.ROOT))) {
            val (before, d1, m1, d2, m2) = m.destructured
            val ends = before.isNotBlank() && ENDS.containsMatchIn(before)
            val begins = before.isNotBlank() && BEGINS.containsMatchIn(before)
            if (ends || !begins && !inTitle) continue
            val month = m1.toIntOrNull() ?: MONTHS.indexOfFirst { m2.folded().startsWith(it) }.let { if (it < 0) null else it % 12 + 1 } ?: continue
            val number = d1.ifEmpty { d2 }.toIntOrNull() ?: continue
            // Without its year, the day is the nearest one of that name.
            (near.year - 1..near.year + 1).mapNotNull { y -> runCatching { LocalDate.of(y, month, number) }.getOrNull() }
                .minByOrNull { abs(it.toEpochDay() - near.toEpochDay()) }?.let(found::add)
        }
        return found
    }

    /** `Tous les samedis`, `Samedi matin : marché`: the days of the week it comes back on. */
    private fun weekdays(a: Alert, title: String): Set<DayOfWeek> {
        val often = OFTEN.findAll("$title ${a.text.folded()}").map { it.value }.toList().ifEmpty { ONCE.findAll(title).map { it.groupValues[1] }.toList() }
        return often.mapNotNull { w -> DAYS.indexOfFirst { w.startsWith(it) }.takeIf { it >= 0 }?.let { DayOfWeek.of(it % 7 + 1) } }.toSet()
    }

    // ----- Reading -----

    /** The words of a message written as a web page, as plain lines. */
    fun plain(html: String): String {
        if ('<' !in html && '&' !in html) return lines(html)
        // Arrows between two towns are not tags.
        var t = BREAK.replace(html, "\n")
        t = ITEM.replace(t, "\n• ")
        t = TAG.replace(t, "")
        return lines(ENTITY.replace(t) { m -> entity(m.groupValues[1]) ?: m.value })
    }

    private fun lines(text: String): String = text.replace("<->", "↔").replace("<>", "↔").lines().map { SPACES.replace(it, " ").trim() }.filter { it.isNotEmpty() && it != "•" }.joinToString("\n")

    private fun entity(name: String): String? = when {
        name.startsWith("#x") || name.startsWith("#X") -> name.drop(2).toIntOrNull(16)
        name.startsWith("#") -> name.drop(1).toIntOrNull()
        else -> ENTITIES[name]?.code
    }?.takeIf { Character.isValidCodePoint(it) && it >= 32 }?.let { String(Character.toChars(it)) }

    /** A title without the pictures some networks put in it, nor the spaces around them. */
    fun title(raw: String): String = SPACES.replace(PICTURES.replace(plain(raw).replace('\n', ' '), ""), " ").trim()

    private val BREAK = Regex("(?i)<(br|/p|/h\\d|/div|/tr|/ul|/table)\\b[^>]*>")
    private val ITEM = Regex("(?i)<li\\b[^>]*>")
    private val TAG = Regex("</?[A-Za-z!][^>]*>")
    private val ENTITY = Regex("&(#?[A-Za-z0-9]+);")
    private val SPACES = Regex("[\\s\\u00A0\\u202F]+")
    private val PICTURES = Regex("[\\x{1F000}-\\x{1FAFF}\\x{2600}-\\x{27BF}\\x{2B00}-\\x{2BFF}\\x{FE0F}\\x{200D}]")
    private val ENTITIES = mapOf(
        "nbsp" to ' ', "amp" to '&', "lt" to '<', "gt" to '>', "quot" to '"', "apos" to '\'', "rsquo" to '’', "lsquo" to '‘', "ldquo" to '“', "rdquo" to '”', "laquo" to '«', "raquo" to '»',
        "hellip" to '…', "ndash" to '–', "mdash" to '—', "bull" to '•', "middot" to '·', "rarr" to '→', "larr" to '←', "euro" to '€', "deg" to '°',
        "agrave" to 'à', "acirc" to 'â', "ccedil" to 'ç', "egrave" to 'è', "eacute" to 'é', "ecirc" to 'ê', "euml" to 'ë', "icirc" to 'î', "iuml" to 'ï', "ocirc" to 'ô', "ugrave" to 'ù', "ucirc" to 'û', "uuml" to 'ü', "ouml" to 'ö', "auml" to 'ä', "szlig" to 'ß', "oelig" to 'œ',
        "Agrave" to 'À', "Ccedil" to 'Ç', "Egrave" to 'È', "Eacute" to 'É', "Ecirc" to 'Ê', "Icirc" to 'Î', "Ocirc" to 'Ô', "OElig" to 'Œ',
    )

    private val HEAD = Regex("(?i)^\\W*(?:en )?directions?(?: de| du| des| d[’'])? *(.+?) *:\\s*$")
    private val DIRECTION = Regex("(?i)\\b(?:en )?directions? (?:de |du |des |d[’'])?([^.,;:\\n]+)")
    private val SENTENCE = Regex("(?<=[.;])\\s+")
    private val DATE = Regex("(.{0,24}?)(?:\\b(\\d{1,2})/(\\d{1,2})(?:/\\d{2,4})?\\b|\\b(\\d{1,2})(?:er)? (janvier|février|fevrier|mars|avril|mai|juin|juillet|août|aout|septembre|octobre|novembre|décembre|decembre|january|february|march|april|may|june|july|august|september|october|november|december)\\b)")
    private val MONTHS = listOf("janv", "fevr", "mars", "avr", "mai", "juin", "juil", "aout", "sept", "oct", "nov", "dec", "jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
    private val ENDS = Regex("(\\bau|\\baux|jusqu[’']au|\\buntil|\\bto|[-–>])\\s*(?:lundi|mardi|mercredi|jeudi|vendredi|samedi|dimanche)?\\s*$")
    private val BEGINS = Regex("(\\bdu|\\ble|\\bles|dès le|à partir du|à compter du|\\bfrom|\\bon)\\s+(?:lundi|mardi|mercredi|jeudi|vendredi|samedi|dimanche)?\\s*$")
    private val DAYS = listOf("lundi", "mardi", "mercredi", "jeudi", "vendredi", "samedi", "dimanche", "monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday")
    private val OFTEN = Regex("\\b(lundis|mardis|mercredis|jeudis|vendredis|samedis|dimanches|mondays|tuesdays|wednesdays|thursdays|fridays|saturdays|sundays)\\b")
    private val ONCE = Regex("\\b(lundi|mardi|mercredi|jeudi|vendredi|samedi|dimanche) (?:matin|midi|soir|apres)\\b")

    // Looked for in folded text: no capitals, no accents, no signs.
    private val STRIKE = Regex("\\b(greve|greves|mouvement social|mouvements sociaux|strike|strikes)\\b")
    private val LIFTS = Regex("\\b(ascenseurs?|escalators?|escaliers?|elevators?|lifts?|bornes?|distributeurs?|agences?)\\b")
    private val GENERAL = Regex("\\b(perturb\\w*|interr?omp\\w*|interrupt\\w*|ne circul\\w+|circulera uniquement|circulent uniquement|retards?|non assures?|non assurees?|suppr\\w+|suspend\\w*|reduite?s?|alleg\\w+|ralenti\\w*|coupee?s?|disrupt\\w*|delay\\w*|reduced|cancell?ed|not running|no service)\\b")
    private val LOCAL = Regex("\\b(desservie?s?|reportee?s?|report|devie\\w*|deviation\\w*|deplacee?s?|deplacement d arret|fermee?s?|fermeture|terminus|travaux|marques?|served|moved|diver\\w+|closed|relocated|works)\\b")
    private val BETWEEN = Regex("\\b(entre .{2,60} et|between .{2,60} and)\\b")
    private val PLACED = Regex("\\b(entre .{2,60} et|arrets?|stations?|gares?|terminus|rue|avenue|boulevard|quai|place|between .{2,60} and|stops?|street)\\b")
    private val COMMON = setOf("gare", "mairie", "centre", "eglise", "ecole", "stade", "poste", "place", "hopital", "marche", "parc", "pont", "port", "station", "terminus", "college", "lycee", "cimetiere")
    private val PLAIN = setOf("gare", "porte", "place", "mairie", "centre", "saint", "rue", "les", "des", "hopital", "pole", "ville", "parc", "pont", "port", "aeroport", "stade", "nord", "sud", "est", "ouest")
}

package org.beyondmaps.core

import java.time.ZonedDateTime
import kotlin.math.roundToInt

/** What the services say about one thing. */
data class Verdict<T>(
    /** The answer kept: the one most services give. */
    val value: T,
    val agree: Set<Service>,
    /** Other answers, by who gives them. */
    val differ: Map<Service, T>,
) {
    /** Asked, and without an answer. */
    fun silent(asked: Set<Service>): Set<Service> = asked - agree - differ.keys

    companion object {
        /**
         * The answer most services share. Two answers are the same when [key] gives the same for both;
         * between equal camps, the one holding the first service in the order of [Service] wins.
         */
        fun <T, K> vote(answers: Map<Service, T>, key: (T) -> K): Verdict<T>? {
            if (answers.isEmpty()) return null
            val camps = answers.entries.sortedBy { it.key }.groupBy { key(it.value) }.values
            val winner = camps.maxByOrNull { it.size } ?: return null
            return Verdict(
                value = winner.first().value,
                agree = winner.map { it.key }.toSet(),
                differ = answers.filterKeys { s -> winner.none { it.key == s } },
            )
        }
    }
}

/** Recognising one place in the answers of several services, and weighing what they say about it. */
object Agreement {
    /** Words that say little about which place it is. */
    private val COMMON = setOf("le", "la", "les", "l", "de", "du", "des", "d", "the", "a", "au", "aux", "et", "and", "of", "en", "sur", "chez")

    /** Numbers one name writes out and another in figures: « Les deux frères », « Les 2 Frères ». */
    private val NUMBERS = mapOf(
        "deux" to "2", "trois" to "3", "quatre" to "4", "cinq" to "5", "six" to "6", "sept" to "7", "huit" to "8", "neuf" to "9", "dix" to "10",
        "two" to "2", "three" to "3", "four" to "4", "five" to "5", "seven" to "7", "eight" to "8", "nine" to "9", "ten" to "10",
    )

    private fun words(name: String): List<String> = name.folded().split(' ').filter { it.isNotEmpty() && it !in COMMON }.map { NUMBERS[it] ?: it }.distinct()

    /**
     * How much two names share, 0 to 1; 1 when every word of the shorter is in the other. A word may be two or three of the
     * other's written together: « Tacos comète » and « Tac'Oz Comète Vieux-Port », « Lunepizza » and « Lune Pizza ».
     */
    fun similarity(a: String, b: String): Double {
        val x = words(a)
        val y = words(b)
        if (x.isEmpty() || y.isEmpty()) return if (a.folded() == b.folded()) 1.0 else 0.0
        val (few, many) = if (x.size <= y.size) x to y else y to x
        val runs = many + joined(many)
        var shared = 0
        var i = 0
        while (i < few.size) {
            if (runs.any { alike(few[i], it) }) {
                shared++
                i++
                continue
            }
            val n = (2..3).firstOrNull { n -> i + n <= few.size && few.subList(i, i + n).joinToString("").let { w -> many.any { alike(w, it) } } }
            if (n != null) shared += n
            i += n ?: 1
        }
        return shared.toDouble() / few.size
    }

    /** Two and three words in a row, written together. */
    private fun joined(words: List<String>): List<String> =
        (2..3).flatMap { n -> (0..words.size - n).map { i -> words.subList(i, i + n).joinToString("") } }

    private fun alike(a: String, b: String) = a == b || (a.length > 4 && b.length > 4 && close(a, b))

    /** One letter apart (a plural, a typing slip). */
    private fun close(a: String, b: String): Boolean {
        if (kotlin.math.abs(a.length - b.length) > 1) return false
        val (short, long) = if (a.length <= b.length) a to b else b to a
        var i = 0
        while (i < short.length && short[i] == long[i]) i++
        return if (short.length == long.length) short.substring(minOf(i + 1, short.length)) == long.substring(minOf(i + 1, long.length))
        else short.substring(i) == long.substring(i + 1)
    }

    fun digits(phone: String?): String? = phone?.filter { it.isDigit() }?.takeLast(9)?.takeIf { it.length >= 8 }

    fun host(url: String?): String? = url?.lowercase()?.substringAfter("://")?.substringBefore('/')?.substringBefore('?')
        ?.removePrefix("www.")?.takeIf { it.contains('.') }

    /** Whether two kinds can name the same place. */
    private fun compatible(a: Kind, b: Kind): Boolean {
        if (a == b) return true
        val loose = setOf(Kind.Place, Kind.Services, Kind.Shop)
        if (a in loose || b in loose) return !(a.isAddress || b.isAddress) && Kind.Parking !in setOf(a, b)
        val families = listOf(
            setOf(Kind.Food, Kind.Cafe, Kind.Bar, Kind.Bakery),
            setOf(Kind.Grocery, Kind.Bakery),
            setOf(Kind.Pharmacy, Kind.Health),
            setOf(Kind.Rail, Kind.Tram, Kind.Metro, Kind.Bus),
            setOf(Kind.Culture, Kind.Cinema, Kind.Park, Kind.Worship),
        )
        return families.any { a in it && b in it }
    }

    fun same(a: Place, b: Place): Boolean {
        if (a.kind.isAddress || b.kind.isAddress) {
            if (!a.kind.isAddress || !b.kind.isAddress) return false
            val apart = Geodesy.quick(a.position, b.position)
            if (a.kind == Kind.Address && b.kind == Kind.Address) {
                val number = { p: Place -> p.address.number?.folded() }
                return apart < 400 && number(a) == number(b) && similarity(a.address.street ?: a.name, b.address.street ?: b.name) >= 0.99
            }
            return a.kind == b.kind && apart < 5_000 && a.name.folded() == b.name.folded()
        }
        if (!compatible(a.kind, b.kind)) return false
        val apart = Geodesy.quick(a.position, b.position)
        val large = a.kind in setOf(Kind.Rail, Kind.Airport, Kind.Park, Kind.Health, Kind.School)
        if (apart > if (large) 500 else 180) return false
        val phone = digits(a.phone)
        if (phone != null && phone == digits(b.phone)) return true
        val likeness = similarity(a.name, b.name)
        return likeness >= 0.99 || (likeness >= 0.6 && apart < 70)
    }

    /**
     * The results of several services as one list: the same place once, with everyone who knows it. The order is that of
     * the first service to give each place, with those known to more services moved up; [lead] goes first between equals.
     */
    fun merge(results: Map<Service, List<Place>>, lead: Service = Service.Mapbox): List<Found> {
        class Group(val rank: Double, val members: LinkedHashMap<Service, Place>)

        val groups = ArrayList<Group>()
        for (service in Service.entries) {
            results[service]?.forEachIndexed { index, place ->
                val home = groups.filter { service !in it.members }
                    .filter { g -> g.members.values.any { same(it, place) } }
                    .minByOrNull { g -> g.members.values.minOf { Geodesy.quick(it.position, place.position) } }
                // A service may list one place twice: the second is dropped.
                val twice = groups.any { g -> g.members[service]?.let { same(it, place) && Geodesy.quick(it.position, place.position) < 60 } == true }
                when {
                    home != null -> home.members[service] = place
                    !twice -> groups += Group(index + if (service == lead) 0.0 else 0.5, linkedMapOf(service to place))
                }
            }
        }
        return groups.sortedBy { it.rank - 3.0 * (it.members.size - 1) }.map { Found(best(it.members), it.members) }
    }

    /** Each detail from the services that give it: the majority where they can be compared, else the first. */
    fun best(by: Map<Service, Place>): Place {
        val places = Service.entries.mapNotNull { by[it] }
        val lead = places.first()
        fun <T : Any> first(get: (Place) -> T?): T? = places.firstNotNullOfOrNull(get)
        val verdicts = Facts(by)
        return lead.copy(
            kind = places.map { it.kind }.firstOrNull { it != Kind.Place } ?: lead.kind,
            position = position(places.map { it.position }),
            address = if (lead.address.line != null) lead.address else first { p -> p.address.takeIf { it.line != null } } ?: lead.address,
            fullAddress = first { it.fullAddress },
            category = first { it.category },
            brand = first { it.brand },
            phone = verdicts.phone?.value,
            website = verdicts.website?.value,
            email = first { it.email },
            rating = first { it.rating },
            reviews = first { it.reviews },
            price = first { it.price },
            hours = verdicts.hours?.value,
            photos = first { p -> p.photos.takeIf { it.isNotEmpty() } } ?: emptyList(),
            extras = places.flatMap { it.extras }.distinctBy { it.first },
            entrance = first { it.entrance },
        )
    }

    /** The position nearest to all the others: one service far off does not pull it. */
    fun position(points: List<LatLon>): LatLon = points.minBy { p -> points.sumOf { Geodesy.quick(p, it) } }

    /** Meters between the two positions farthest apart. */
    fun spread(points: Collection<LatLon>): Int = points.maxOf { a -> points.maxOf { b -> Geodesy.quick(a, b) } }.roundToInt()
}

/** What the services that know a place say about it, detail by detail. */
class Facts(by: Map<Service, Place>, now: ZonedDateTime = ZonedDateTime.now()) {
    private fun <T : Any> answers(by: Map<Service, Place>, get: (Place) -> T?): Map<Service, T> =
        by.mapNotNull { (s, p) -> get(p)?.let { s to it } }.toMap()

    val phone: Verdict<String>? = Verdict.vote(answers(by) { it.phone }) { Agreement.digits(it) ?: it }
    val website: Verdict<String>? = Verdict.vote(answers(by) { it.website }) { Agreement.host(it) ?: it }

    /** Compared on today's openings: what matters to someone about to go. */
    val hours: Verdict<OpeningHours>? = Verdict.vote(answers(by) { it.hours }) { if (it.always) null else it.signature(now.dayOfWeek) }
    val address: Verdict<String>? = Verdict.vote(answers(by) { it.address.line }) { line ->
        line.folded().replace(Regex("\\b(rue|r|avenue|av|ave|boulevard|bd|blvd|place|pl|cours|cr|route|rte|chemin|ch|allee|all|quai|du|de|des|la|le|l|d)\\b"), "").replace(" ", "")
    }

    /** Positions within 40 m of the kept one agree with it. */
    val position: Verdict<LatLon>? = answers(by) { it.position }.takeIf { it.isNotEmpty() }?.let { all ->
        val kept = Agreement.position(all.values.toList())
        val near = all.filterValues { Geodesy.quick(it, kept) <= 40 }
        Verdict(kept, near.keys, all - near.keys)
    }
}

package org.beyondmaps.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import org.beyondmaps.core.Agreement
import org.beyondmaps.core.Bounds
import org.beyondmaps.core.Category
import org.beyondmaps.core.Found
import org.beyondmaps.core.Geodesy
import org.beyondmaps.core.Kind
import org.beyondmaps.core.LatLon
import org.beyondmaps.core.Place
import org.beyondmaps.core.Service
import org.beyondmaps.core.Suggestion

/** How one service did on a question. */
sealed interface Reply {
    data class Gave(val count: Int) : Reply
    data class Failed(val failure: Failure) : Reply
}

data class SearchResult(
    val places: List<Found>,
    val replies: Map<Service, Reply>,
    /** Some services have not answered yet. */
    val waiting: Boolean,
) {
    /** The reason to give when there is nothing to show: none when a service did answer. */
    val failure: Failure? get() = replies.values.let { all -> if (all.isNotEmpty() && all.all { it is Reply.Failed }) (all.first() as Reply.Failed).failure else null }
}

/** Runs [block], turning a failure into a value. Cancellation goes through. */
internal suspend fun <T> attempt(limitMs: Long, block: suspend () -> T): Result<T> = try {
    Result.success(withTimeout(limitMs) { block() })
} catch (e: TimeoutCancellationException) {
    Result.failure(ServiceException(Failure.Timeout, "request"))
} catch (e: CancellationException) {
    throw e
} catch (e: ServiceException) {
    Result.failure(e)
} catch (e: RuntimeException) {
    // An answer of an unforeseen shape is that service's failure, not the app's.
    Result.failure(ServiceException(Failure.BadAnswer, "request", e.toString()))
}

internal val Throwable.failure: Failure get() = (this as? ServiceException)?.failure ?: Failure.BadAnswer

/** Puts a question about places to the four services at once, and makes one answer of theirs. */
class PlaceRepository(private val mapbox: MapboxPlaces, private val here: HerePlaces, private val tomtom: TomTomPlaces, private val esri: EsriPlaces) {
    private val services: List<PlaceService> = listOf(mapbox, here, tomtom, esri)
    private val available get() = services.filter { it.available }

    /** The services that can be asked: those with a key. */
    val asked: Set<Service> get() = available.map { it.service }.toSet()

    /**
     * Asks every service. The first result comes when all have answered or after [GRACE_MS], whichever is first; later
     * answers complete it.
     */
    private fun askAll(lead: Service, arrange: (List<Found>) -> List<Found> = { it }, ask: suspend (PlaceService) -> List<Place>): Flow<SearchResult> = channelFlow {
        val lock = Mutex()
        val lists = LinkedHashMap<Service, List<Place>>()
        val replies = LinkedHashMap<Service, Reply>()
        val started = System.nanoTime()
        val all = available
        if (all.isEmpty()) {
            send(SearchResult(emptyList(), mapOf(Service.Mapbox to Reply.Failed(Failure.NoKey)), false))
            return@channelFlow
        }
        suspend fun publish() = send(SearchResult(arrange(Agreement.merge(lists, lead)), replies.toMap(), replies.size < all.size))
        val grace = launch {
            kotlinx.coroutines.delay(GRACE_MS)
            lock.withLock { if (lists.values.any { it.isNotEmpty() } && replies.size < all.size) publish() }
        }
        for (service in all) launch {
            val answer = attempt(LIMIT_MS) { ask(service) }
            lock.withLock {
                answer.onSuccess {
                    lists[service.service] = it
                    replies[service.service] = Reply.Gave(it.size)
                }.onFailure { replies[service.service] = Reply.Failed(it.failure) }
                val late = (System.nanoTime() - started) / 1_000_000 >= GRACE_MS
                if (replies.size == all.size || (late && answer.getOrNull()?.isNotEmpty() == true)) publish()
                if (replies.size == all.size) grace.cancel()
            }
        }
    }

    fun search(text: String, near: LatLon?, within: Bounds? = null): Flow<SearchResult> =
        askAll(Service.Here, { nearby(it, near) }) { it.search(text, near, within, if (it.service == Service.Mapbox) 10 else 20) }

    fun category(category: Category, name: String, center: LatLon, radiusM: Double): Flow<SearchResult> = askAll(
        lead = Service.Here,
        arrange = { list -> list.filter { Geodesy.quick(it.best.position, center) <= radiusM * 1.1 }.sortedBy { Geodesy.quick(it.best.position, center) } },
    ) { it.category(category, name, center, radiusM, 40) }

    /** Suggestions for what is being typed: HERE's, with Mapbox's places and addresses. */
    suspend fun suggest(text: String, near: LatLon?): List<Suggestion> = coroutineScope {
        val fromHere = async { attempt(SUGGEST_MS) { here.suggest(text, near) } }
        val places = async { attempt(SUGGEST_MS) { mapbox.suggestPlaces(text, near) } }
        val addresses = async { attempt(SUGGEST_MS) { mapbox.suggestAddresses(text, near) } }
        val hereItems = fromHere.await().getOrDefault(emptyList())
        val hereAddresses = hereItems.count { it.second?.kind?.isAddress == true }
        val mapboxPlaces = places.await().getOrDefault(emptyList())
        val mapboxAddresses = addresses.await().getOrDefault(emptyList())
        // Typing an address and typing a name call for different orders: the service that recognised one decides.
        val address = text.any { it.isDigit() } && (hereAddresses > 0 || mapboxAddresses.any { it.kind == Kind.Address })
        val merged = Agreement.merge(
            mapOf(Service.Here to hereItems.mapNotNull { it.second }, Service.Mapbox to if (address) mapboxAddresses + mapboxPlaces else mapboxPlaces + mapboxAddresses),
            lead = Service.Here,
        )
        if (merged.isEmpty() && fromHere.await().isFailure && places.await().isFailure && addresses.await().isFailure) throw fromHere.await().exceptionOrNull()!!
        hereItems.filter { it.second == null }.take(1).map { Suggestion.OfText(it.first) } + nearby(merged, near).take(9).map { Suggestion.OfPlace(it) }
    }

    /** Namesakes at the other end of the country go when there is one around the corner. */
    private fun nearby(list: List<Found>, near: LatLon?): List<Found> {
        if (near == null) return list
        fun away(f: Found) = Geodesy.quick(f.best.position, near)
        if (list.none { !it.best.kind.isAddress && away(it) < 30_000 }) return list
        return list.filter { it.best.kind.isAddress || away(it) < 150_000 }
    }

    /**
     * Asks the services that have not spoken yet about a place, so that its facts can be compared. [within]: how far the
     * answers may be, for places that share their name with the next one of their kind. [heard]: told of each answer as it comes.
     */
    suspend fun describe(found: Found, within: Double = Double.MAX_VALUE, heard: (Service) -> Unit = {}): Found = coroutineScope {
        val place = found.best
        if (place.kind.isAddress) return@coroutineScope found
        val more = available.filter { it.service !in found.by }.map { service ->
            async {
                attempt(LIMIT_MS) { service.lookup(place.name, place.position) }.getOrNull()
                    ?.filter { (Agreement.same(place, it) || found.by.values.any { known -> Agreement.same(known, it) }) && Geodesy.quick(it.position, place.position) < within }
                    ?.minByOrNull { Geodesy.quick(it.position, place.position) }?.let { service.service to it }?.also { heard(it.first) }
            }
        }.mapNotNull { it.await() }.toMap()
        val by = Service.entries.mapNotNull { s -> (found.by[s] ?: more[s])?.let { s to it } }.toMap()
        if (by.isEmpty()) return@coroutineScope found
        val best = Agreement.best(by)
        // Picked on the map, it stays where it was touched.
        Found(best.copy(name = place.name, kind = if (place.kind == Kind.Place) best.kind else place.kind, position = if (found.by.isEmpty()) place.position else best.position), by)
    }

    /** The address at a point, as the services see it. */
    suspend fun address(at: LatLon, heard: (Service) -> Unit = {}): Found? = coroutineScope {
        val answers = available.map { s -> async { s.service to attempt(LIMIT_MS) { s.reverse(at) }.also { if (it.getOrNull() != null) heard(s.service) } } }.map { it.await() }
        val by = answers.mapNotNull { (s, r) -> r.getOrNull()?.let { s to it } }.toMap()
        if (by.isEmpty()) {
            answers.firstNotNullOfOrNull { it.second.exceptionOrNull() }?.let { throw it }
            return@coroutineScope null
        }
        // An answer far from the point is about somewhere else.
        val near = by.filterValues { Geodesy.quick(it.position, at) < 150 }.ifEmpty { by }
        Found(Agreement.best(near), near)
    }

    /** The address at a point from one service only: the fewer who know where one has been, the better. */
    suspend fun addressBy(at: LatLon, first: Service = Service.Here): Place? = (available.firstOrNull { it.service == first } ?: available.firstOrNull())?.reverse(at)

    suspend fun extras(found: Found): PlaceExtras? = coroutineScope {
        val id = found.by[Service.Mapbox]?.sourceId ?: return@coroutineScope null
        if (found.best.kind.isAddress) return@coroutineScope null
        val record = async { attempt(LIMIT_MS) { mapbox.extras(id) }.getOrNull() }
        val rating = async { attempt(LIMIT_MS) { mapbox.rating(id) }.getOrNull() }
        val a = record.await()
        val b = rating.await()
        if (a == null && b == null) null
        else PlaceExtras(a?.photos.orEmpty().ifEmpty { b?.photos.orEmpty() }, b?.rating, a?.attributes.orEmpty(), a?.busy.orEmpty(), a?.closedForGood ?: false)
    }

    private companion object {
        const val GRACE_MS = 700L
        const val LIMIT_MS = 9_000L
        const val SUGGEST_MS = 4_000L
    }
}

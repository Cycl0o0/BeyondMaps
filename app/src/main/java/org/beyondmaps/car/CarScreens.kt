package org.beyondmaps.car

import android.Manifest
import android.text.Spannable
import android.text.SpannableString
import android.text.TextUtils
import androidx.car.app.Screen
import androidx.car.app.ScreenManager
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarColor
import androidx.car.app.model.DurationSpan
import androidx.car.app.model.ForegroundCarColorSpan
import androidx.car.app.model.GridItem
import androidx.car.app.model.GridTemplate
import androidx.car.app.model.Header
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.ParkedOnlyOnClickListener
import androidx.car.app.model.Row
import androidx.car.app.model.SearchTemplate
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.MapController
import androidx.car.app.navigation.model.MapWithContentTemplate
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.beyondmaps.R
import org.beyondmaps.core.Category
import org.beyondmaps.core.Congestion
import org.beyondmaps.core.Format
import org.beyondmaps.core.Geodesy
import org.beyondmaps.core.Kind
import org.beyondmaps.core.LatLon
import org.beyondmaps.core.OpenStatus
import org.beyondmaps.core.Place
import org.beyondmaps.core.Route
import org.beyondmaps.core.Service
import org.beyondmaps.core.Suggestion
import org.beyondmaps.core.TravelMode
import org.beyondmaps.data.Recent
import org.beyondmaps.data.Role
import org.beyondmaps.data.RouteRequest
import org.beyondmaps.data.attempt
import org.beyondmaps.data.failure
import org.beyondmaps.map.Markers
import org.beyondmaps.ui.Icons
import org.beyondmaps.ui.label
import java.time.Instant
import java.time.ZonedDateTime
import kotlin.math.abs

/** A screen of the car: the map of the app, and beside it a short list. */
abstract class CarScreen(protected val car: CarSession) : Screen(car.carContext), DefaultLifecycleObserver {
    protected val graph get() = car.graph
    protected val screens: ScreenManager get() = carContext.getCarService(ScreenManager::class.java)

    /** What its map shows, each time it comes to the front. */
    protected abstract val look: CarMap.Look

    init {
        lifecycle.addObserver(this)
    }

    override fun onStart(owner: LifecycleOwner) {
        car.map.look = look
        car.map.onPlace = car::go
        car.map.onAway = ::invalidate
    }

    /** As many as the car allows in a list, and no more than one looks through in a car. */
    protected fun room(type: Int = ConstraintManager.CONTENT_LIMIT_TYPE_LIST) = minOf(carContext.getCarService(ConstraintManager::class.java).getContentLimit(type), 12)

    /** The buttons of the map itself. */
    protected fun hands(): ActionStrip = ActionStrip.Builder().apply { if (car.map.away) addAction(button(Icons.Locate) { car.map.recenter() }) }
        .addAction(button(Icons.Plus) { car.map.closer() }).addAction(button(Icons.Minus) { car.map.farther() }).addAction(Action.PAN).build()

    /** Beside the map. */
    protected fun page(content: Template): Template = MapWithContentTemplate.Builder().setContentTemplate(content).setMapController(MapController.Builder().setMapActionStrip(hands()).build()).build()

    protected fun header(title: String): Header.Builder = Header.Builder().setTitle(title).setStartHeaderAction(Action.BACK)

    protected fun colored(text: String, color: CarColor): CharSequence = SpannableString(text).apply { setSpan(ForegroundCarColorSpan.create(color), 0, length, Spannable.SPAN_INCLUSIVE_INCLUSIVE) }

    /** The street is enough: one does not read a whole address at the wheel. */
    protected fun street(p: Place): String? = (p.address.line ?: p.where?.substringBefore(", "))?.takeIf { it.isNotBlank() && it != p.name }

    /** How far a place is, and whether it is open. */
    protected fun about(p: Place): CharSequence {
        val far = graph.location.distanceTo(p.position)?.let { graph.format.distance(it).toString() }
        val open = p.hours?.status(ZonedDateTime.now()) ?: return far.orEmpty()
        val (word, color) = when (open) {
            is OpenStatus.Closed -> car.say(R.string.closed) to CarColor.RED
            is OpenStatus.Open -> if (open.minutesLeft <= 45) car.say(R.string.closes_soon) to CarColor.YELLOW else car.say(R.string.open) to CarColor.GREEN
            OpenStatus.Always -> car.say(R.string.open) to CarColor.GREEN
        }
        val before = far?.let { "$it · " }.orEmpty()
        return SpannableString(before + word).apply { setSpan(ForegroundCarColorSpan.create(color), before.length, length, Spannable.SPAN_INCLUSIVE_INCLUSIVE) }
    }
}

/** The position has to be allowed, which is done on the phone. */
class CarAsk(private val car: CarSession) : Screen(car.carContext) {
    override fun onGetTemplate(): Template = MessageTemplate.Builder(car.say(R.string.car_allow)).setHeader(Header.Builder().setTitle(car.say(R.string.app_name)).setStartHeaderAction(Action.APP_ICON).build())
        .addAction(
            Action.Builder().setTitle(car.say(R.string.allow)).setBackgroundColor(GO).setOnClickListener(ParkedOnlyOnClickListener.create {
                carContext.requestPermissions(listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)) { granted, _ ->
                    if (granted.isEmpty()) return@requestPermissions
                    car.graph.location.refresh()
                    val screens = carContext.getCarService(ScreenManager::class.java)
                    screens.push(CarHome(car))
                    screens.remove(this)
                }
            }).build(),
        ).build()
}

/** Where to? Home and work first, the places the person keeps, then those they looked at lately; and how long each takes from here. */
class CarHome(car: CarSession) : CarScreen(car) {
    override val look = CarMap.Look.Around

    /** How long and how far it is to a place, by its position. */
    private val times = HashMap<LatLon, String>()
    private var asked: Pair<LatLon, Long>? = null

    init {
        lifecycleScope.launch { combine(graph.saved.items, graph.recents.items) { _, _ -> }.collect { asked = null; invalidate(); ask() } }
    }

    override fun onStart(owner: LifecycleOwner) {
        super.onStart(owner)
        lifecycleScope.launch {
            graph.location.fix.filterNotNull().first()
            ask()
        }
    }

    private fun places(): List<Pair<Place, Role?>> {
        val saved = graph.saved.items.value.sortedWith(compareBy({ it.role }, { graph.location.distanceTo(it.position) ?: 0.0 }))
        val lately = graph.recents.items.value.filter { r -> r.position != null && saved.none { Geodesy.quick(it.position, r.position) < 40 } }
        return (saved.map { Place(it.name, it.position, it.kind, null, fullAddress = it.where) to it.role } + lately.map { Place(it.text, it.position!!, it.kind ?: Kind.Place, null, fullAddress = it.where) to null }).take(room())
    }

    /** At most every five minutes, or after a real move. */
    private fun ask() {
        val here = graph.location.fix.value?.position ?: return
        val now = System.currentTimeMillis()
        asked?.let { (at, then) -> if (now - then < 5 * 60_000 && Geodesy.quick(at, here) < 2_000) return }
        asked = here to now
        lifecycleScope.launch {
            places().map { it.first.position }.filter { Geodesy.quick(it, here) > 60 }.take(6).map { to ->
                async { attempt(10_000) { graph.routes.routes(graph.request(listOf(here, to), TravelMode.Drive).copy(alternatives = false)) }.getOrNull()?.firstOrNull()?.let { times[to] = "${Format.duration(it.durationS)} · ${graph.format.distance(it.distanceM)}" } }
            }.awaitAll()
            invalidate()
        }
    }

    override fun onGetTemplate(): Template {
        val list = ItemList.Builder().setNoItemsMessage(car.say(R.string.car_nothing))
        for ((place, role) in places()) {
            val mark = when (role) {
                Role.Home -> disc(Icons.Home, Markers.Look.Home)
                Role.Work -> disc(Icons.Work, Markers.Look.Work)
                Role.Parked -> disc(Icons.Parking, Markers.Look.Parked)
                Role.Favorite -> disc(Markers.icon(place.kind, Markers.Look.Kept), Markers.Look.Kept)
                null -> disc(Icons.Recent, Markers.Look.Found)
            }
            val far = times[place.position] ?: graph.location.distanceTo(place.position)?.let { graph.format.distance(it).toString() }
            list.addItem(Row.Builder().setTitle(place.name.ifBlank { car.say(R.string.destination) }).setImage(mark, Row.IMAGE_TYPE_SMALL).apply { far?.let(::addText); if (role == null) street(place)?.let(::addText) }.setBrowsable(true).setOnClickListener { car.go(place) }.build())
        }
        return page(
            ListTemplate.Builder().setSingleList(list.build()).setHeader(
                Header.Builder().setTitle(car.say(R.string.car_where)).setStartHeaderAction(Action.APP_ICON)
                    .addEndHeaderAction(button(Icons.Search) { screens.push(CarSearch(car)) }).addEndHeaderAction(button(Icons.Fuel) { screens.push(CarAround(car)) }).build(),
            ).build(),
        )
    }
}

/** What one needs on the road, around here. */
class CarAround(car: CarSession) : CarScreen(car) {
    override val look = CarMap.Look.Around

    override fun onGetTemplate(): Template {
        val list = ItemList.Builder()
        for (c in WANTED.take(room(ConstraintManager.CONTENT_LIMIT_TYPE_GRID))) {
            list.addItem(GridItem.Builder().setTitle(car.say(c.label)).setImage(disc(Icons.of(c.kind), Markers.Look.Found), GridItem.IMAGE_TYPE_LARGE).setOnClickListener { screens.push(CarPlaces(car, Looked.Of(c))) }.build())
        }
        return page(GridTemplate.Builder().setSingleList(list.build()).setHeader(header(car.say(R.string.nearby)).build()).build())
    }

    private companion object {
        val WANTED = listOf(Category.Fuel, Category.Charging, Category.Parking, Category.Restaurants, Category.Cafes, Category.Groceries, Category.Pharmacies, Category.Hospitals, Category.Hotels)
    }
}

/** What is looked for: words, or a kind of place. */
sealed interface Looked {
    data class For(val text: String) : Looked
    data class Of(val category: Category) : Looked
}

/** Looked for aloud, or typed while the car is parked. */
class CarSearch(car: CarSession) : CarScreen(car) {
    override val look = CarMap.Look.Around
    private var text = ""
    private var found: List<Suggestion> = emptyList()
    private var busy = false
    private var asking: Job? = null

    private fun type(next: String) {
        text = next.trim()
        asking?.cancel()
        if (text.length < 2) {
            found = emptyList()
            busy = false
            return invalidate()
        }
        asking = lifecycleScope.launch {
            delay(250)
            busy = true
            invalidate()
            found = attempt(6_000) { graph.places.suggest(text, graph.location.fix.value?.position) }.getOrDefault(emptyList())
            busy = false
            invalidate()
        }
    }

    private fun submit(words: String) {
        if (words.isBlank()) return
        LatLon.parse(words)?.let { return car.go(Place(car.say(R.string.dropped_pin), it, Kind.Address, null)) }
        graph.recents.add(Recent(words.trim()))
        screens.push(CarPlaces(car, Looked.For(words.trim())))
    }

    override fun onGetTemplate(): Template {
        val builder = SearchTemplate.Builder(object : SearchTemplate.SearchCallback {
            override fun onSearchTextChanged(searchText: String) = type(searchText)
            override fun onSearchSubmitted(searchText: String) = submit(searchText)
        }).setHeaderAction(Action.BACK).setSearchHint(car.say(R.string.search_hint)).setShowKeyboardByDefault(true)
        if (busy) return builder.setLoading(true).build()
        val list = ItemList.Builder()
        if (text.length < 2) {
            for (r in graph.recents.items.value.take(room())) {
                list.addItem(Row.Builder().setTitle(r.text).setImage(disc(Icons.Recent, Markers.Look.Found), Row.IMAGE_TYPE_SMALL).apply { r.where?.let(::addText) }.setOnClickListener {
                    r.position?.let { car.go(Place(r.text, it, r.kind ?: Kind.Place, null, fullAddress = r.where)) } ?: submit(r.text)
                }.build())
            }
        } else {
            for (s in found.take(room())) list.addItem(
                when (s) {
                    is Suggestion.OfPlace -> s.found.best.let { p -> Row.Builder().setTitle(p.name).addText(listOfNotNull(graph.location.distanceTo(p.position)?.let { graph.format.distance(it).toString() }, p.where?.substringBefore(", ")?.takeIf { it != p.name }, p.address.city).joinToString(" · ").ifEmpty { " " }).setImage(disc(Icons.of(p.kind), Markers.Look.Found), Row.IMAGE_TYPE_SMALL).setOnClickListener { car.go(p) } }
                    is Suggestion.OfCategory -> Row.Builder().setTitle(car.say(s.category.label)).setImage(disc(Icons.of(s.category.kind), Markers.Look.Found), Row.IMAGE_TYPE_SMALL).setOnClickListener { screens.push(CarPlaces(car, Looked.Of(s.category))) }
                    is Suggestion.OfText -> Row.Builder().setTitle(s.title).setImage(disc(Icons.Search, Markers.Look.Found), Row.IMAGE_TYPE_SMALL).setOnClickListener { submit(s.title) }
                }.build(),
            )
            list.setNoItemsMessage(car.say(R.string.nothing_found))
        }
        return builder.setItemList(list.build()).build()
    }
}

/** What was found, the nearest first, on the map and in a list. */
class CarPlaces(car: CarSession, private val what: Looked) : CarScreen(car) {
    private var places: List<Place>? = null
    private var waiting = true
    private var trouble: String? = null
    override val look get() = CarMap.Look.Places(places.orEmpty())

    init {
        lifecycleScope.launch {
            val here = graph.location.fix.value?.position ?: withTimeoutOrNull(8_000) { graph.location.fix.filterNotNull().first().position }
            val flow = when (what) {
                is Looked.For -> graph.places.search(what.text, here)
                is Looked.Of -> if (here == null) return@launch run { waiting = false; places = emptyList(); invalidate() } else graph.places.category(what.category, car.say(what.category.label), here, 6_000.0)
            }
            flow.collect { result ->
                waiting = result.waiting
                val found = result.places.map { it.best }.take(room())
                // Shown once, when a full list is there or everyone has answered: one that changes is touched in the wrong place.
                if (result.waiting && found.size < room()) return@collect
                if (places != null) return@collect
                places = found
                trouble = result.failure?.let(graph.words::failure)
                if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) car.map.look = look
                invalidate()
            }
        }
    }

    override fun onGetTemplate(): Template {
        val header = header(when (what) { is Looked.For -> what.text; is Looked.Of -> car.say(what.category.label) }).build()
        val all = places ?: return page(ListTemplate.Builder().setHeader(header).setLoading(true).build())
        val list = ItemList.Builder().setNoItemsMessage(trouble ?: car.say(R.string.nothing_found))
        for (p in all) {
            list.addItem(Row.Builder().setTitle(p.name).addText(about(p)).apply { street(p)?.let(::addText) }.setImage(disc(Icons.of(p.kind), Markers.Look.Found), Row.IMAGE_TYPE_SMALL).setBrowsable(true).setOnClickListener { car.go(p) }.build())
        }
        return page(ListTemplate.Builder().setHeader(header).setSingleList(list.build()).build())
    }
}

/** The ways to a place, the fastest first; what the other services say of it; and go. */
class CarWays(car: CarSession, private val to: Place) : CarScreen(car) {
    private var routes: List<Route>? = null
    private var request: RouteRequest? = null
    private var chosen = 0
    private var trouble: String? = null
    override val look get() = CarMap.Look.Ways(routes.orEmpty(), chosen, to)

    init {
        find()
    }

    override fun onStart(owner: LifecycleOwner) {
        super.onStart(owner)
        car.map.onWay = { i -> if (i in routes.orEmpty().indices) choose(i) }
    }

    private fun find() {
        trouble = null
        routes = null
        lifecycleScope.launch {
            val here = graph.location.fix.value?.position ?: withTimeoutOrNull(10_000) { graph.location.fix.filterNotNull().first().position }
            if (here == null) {
                trouble = car.say(R.string.waiting_position)
                return@launch invalidate()
            }
            val asked = graph.request(listOf(here, to.entrance ?: to.position), TravelMode.Drive)
            request = asked
            // Every service's ways, those that answer within a few seconds: the car shows its list once.
            var found: List<Route>? = null
            try {
                withTimeoutOrNull(10_000) { graph.routes.all(asked).collect { found = it } }
                if (found == null) found = graph.routes.routes(asked)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                trouble = graph.words.failure(e.failure)
            }
            found?.let {
                routes = it.take(3)
                car.map.look = look
            }
            invalidate()
        }
    }

    private fun choose(i: Int) {
        if (i == chosen) return
        chosen = i
        car.map.look = look
        invalidate()
    }

    private fun leave() {
        val route = routes?.getOrNull(chosen) ?: return
        val asked = request ?: return
        lifecycleScope.launch { car.start(attempt(6_000) { graph.routes.complete(route) }.getOrDefault(route), asked, to.name) }
    }

    /** What the traffic does to a way, what it costs, and who thinks it takes another time altogether. */
    private fun state(r: Route, i: Int): CharSequence? {
        val late = r.typicalS?.let { r.durationS - it } ?: 0.0
        val jammed = r.congestion.filter { it.value >= Congestion.Heavy }.sumOf { it.to - it.from }
        val traffic: Pair<String, CarColor>? = when {
            r.congestion.isEmpty() -> null
            late > 240 -> car.say(R.string.traffic_slower, Format.minutes(late)) to CarColor.RED
            late < -240 -> car.say(R.string.traffic_faster, Format.minutes(-late)) to CarColor.GREEN
            jammed > r.geometry.size / 20 -> car.say(R.string.traffic_some) to CarColor.YELLOW
            else -> null
        }
        val toll = if (!r.hasToll) null else r.toll?.let { car.say(R.string.toll_of, "%.2f %s".format(graph.locale, it.amount, if (it.currency == "EUR") "€" else it.currency)) } ?: car.say(R.string.toll)
        // A service that gives the same way, but another time altogether.
        val apart = r.said.maxByOrNull { abs(it.durationS - r.durationS) }?.takeIf { abs(it.durationS - r.durationS) > maxOf(240.0, r.durationS * 0.2) }?.let { car.say(R.string.car_says, it.router.label, Format.duration(it.durationS)) }
        val rest = listOfNotNull(toll, apart).joinToString(" · ")
        if (traffic == null) return rest.ifEmpty { null }
        val (words, color) = traffic
        return if (rest.isEmpty()) colored(words, color) else TextUtils.concat(colored(words, color), " · $rest")
    }

    override fun onGetTemplate(): Template {
        val header = header(to.name.ifBlank { car.say(R.string.destination) }).build()
        val all = routes
        trouble?.let { text ->
            return page(MessageTemplate.Builder(text).setHeader(header).setIcon(icon(Icons.Offline)).addAction(Action.Builder().setTitle(car.say(R.string.retry)).setOnClickListener { find(); invalidate() }.build()).build())
        }
        if (all == null) return page(ListTemplate.Builder().setHeader(header).setLoading(true).build())
        val list = ItemList.Builder().setSelectedIndex(chosen).setOnSelectedListener(::choose)
        all.forEachIndexed { i, r ->
            val time = SpannableString("${Format.duration(r.durationS)} · ${graph.format.distance(r.distanceM)}").apply { setSpan(DurationSpan.create(whole(r.durationS)), 0, indexOf(" · "), Spannable.SPAN_INCLUSIVE_INCLUSIVE) }
            val arrival = car.say(R.string.arrival_at, graph.format.time(r.arrivalAt(Instant.now())))
            // What it emits goes with the roads, as on the phone: on the second line.
            val co2 = org.beyondmaps.core.Emissions.of(r, graph.settings.state.value.car)?.let { car.say(R.string.co2_of, graph.format.carbon(it).toString()) }
            val second = listOfNotNull(roads(r)?.let { car.say(R.string.via, it) }, co2).joinToString(" · ").ifEmpty { null }
            list.addItem(Row.Builder().setTitle(time).addText(state(r, i)?.let { TextUtils.concat(arrival, " · ", it) } ?: arrival).apply { second?.let(::addText) }.build())
        }
        // Newer templates have no button to leave with: this one is made for it.
        @Suppress("DEPRECATION")
        return androidx.car.app.navigation.model.RoutePreviewNavigationTemplate.Builder().setHeader(header).setItemList(list.build())
            .setNavigateAction(Action.Builder().setTitle(car.say(R.string.go)).setBackgroundColor(GO).setOnClickListener(::leave).build()).setMapActionStrip(hands()).build()
    }

    /** The roads that tell a way from another, in the few words one reads while driving. */
    private fun roads(r: Route): String? = r.summary.split(", ").filter { it.isNotBlank() }.let { all -> all.take(2).joinToString(", ").takeIf { it.length <= 26 } ?: all.firstOrNull() }?.ifEmpty { null }
}

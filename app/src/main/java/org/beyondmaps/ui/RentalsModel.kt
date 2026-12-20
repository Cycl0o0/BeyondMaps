package org.beyondmaps.ui

import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch
import org.beyondmaps.core.Bounds
import org.beyondmaps.core.Found
import org.beyondmaps.core.Geodesy
import org.beyondmaps.core.LatLon
import org.beyondmaps.core.Rental
import org.beyondmaps.core.Rentals
import org.beyondmaps.data.attempt
import org.beyondmaps.data.failure
import kotlin.math.cos

// The shared bikes, scooters and cars: the part of AppModel that deals with them. Transitous reads the operators' own
// feeds; it is asked for what is around the person, and for what the map shows in its transit view.

/** How far around the person the home card looks. */
internal const val RENTALS_AROUND_M = 500

/** On the home card: asked again every two minutes, or 150 m further, while the card can be seen. */
internal fun AppModel.refreshRentals(home: HomePanel, here: LatLon) {
    val now = System.currentTimeMillis()
    val last = rentalsAt
    if (last != null && now - last.second < 120_000 && Geodesy.quick(last.first, here) < 150) return
    rentalsAt = here to now
    viewModelScope.launch {
        attempt(12_000) { graph.transit.rentals(here, RENTALS_AROUND_M) }
            .onSuccess {
                home.rentals = Load.Ready(it)
                home.rentalsAsked = System.currentTimeMillis()
            }
            .onFailure { if (home.rentals.value == null) home.rentals = Load.Failed(it.failure) }
    }
}

/** All that is around, the nearest first: what the home card already knows, when it is fresh and from here. */
fun AppModel.openRentals() {
    val here = fix.value?.position ?: map.center ?: return
    val p = RentalsPanel(here)
    val home = stack.firstOrNull() as? HomePanel
    val known = home?.rentals.value
    val at = rentalsAt
    push(p)
    if (home != null && known != null && at != null && Geodesy.quick(at.first, here) < 100 && System.currentTimeMillis() - (home.rentalsAsked ?: 0) < 60_000) {
        p.rentals = Load.Ready(known.sortedBy { Geodesy.quick(it.at, here) })
        p.asked = home.rentalsAsked
    } else loadRentals(p)
}

internal fun AppModel.loadRentals(p: RentalsPanel) {
    viewModelScope.launch {
        attempt(12_000) { graph.transit.rentals(p.around, RENTALS_AROUND_M) }
            .onSuccess {
                p.rentals = Load.Ready(it.sortedBy { r -> Geodesy.quick(r.at, p.around) })
                p.asked = System.currentTimeMillis()
            }
            .onFailure { if (p.rentals !is Load.Ready) p.rentals = Load.Failed(it.failure) }
    }
}

fun AppModel.retry(p: RentalsPanel) {
    p.rentals = Load.Busy
    loadRentals(p)
}

/** One station or spot; another one tapped on the map takes its place. */
fun AppModel.openRental(r: Rental, asked: Long?) {
    val next = RentalPanel(r, asked)
    if (panel is RentalPanel) replace(next) else push(next)
    map.goTo(r.at)
}

/** How far around a station the operators' feeds are asked for it. */
private const val STATION_AROUND_M = 120

/**
 * A station of shared bikes, touched on the map or found: what it holds now, from its operator's feed. What the home card
 * or the transit view holds answers at once; else Transitous is asked around it. Without a station there: the place.
 */
internal fun AppModel.openStation(found: Found, move: Boolean, nameless: Boolean, replacing: Boolean = false) {
    val at = found.best.position
    val name = found.best.name.takeIf { !nameless }
    val now = System.currentTimeMillis()
    val home = stack.firstOrNull() as? HomePanel
    val inView = rentalsIn
    val known = listOf(
        home?.rentals.value.takeIf { now - (home?.rentalsAsked ?: 0) < 120_000 } to home?.rentalsAsked,
        mapRentals.takeIf { inView != null && now - inView.second < 120_000 && at in inView.first } to inView?.second,
    )
    for ((list, asked) in known) {
        val r = list?.let { Rentals.station(it, at, name) } ?: continue
        if (replacing) stack.removeAt(stack.lastIndex)
        return openRental(r, asked)
    }
    val from = panel
    viewModelScope.launch {
        val all = attempt(3_000) { graph.transit.rentals(at, STATION_AROUND_M) }.getOrNull()
        // The person has gone elsewhere meanwhile.
        if (panel !== from || guidance.value != null) return@launch
        if (replacing) stack.removeAt(stack.lastIndex)
        val r = all?.let { Rentals.station(it, at, name) }
        if (r != null) openRental(r, System.currentTimeMillis()) else showPlace(found, move, nameless)
    }
}

/** A mark of the map. */
internal fun AppModel.openRentalMark(id: String) {
    if (guidance.value != null) return
    val (shown, _) = rentalsShown()
    val r = shown.firstOrNull { it.id == id } ?: return
    val asked = (panel as? RentalPanel)?.asked ?: (stack.lastOrNull { it is RentalsPanel } as? RentalsPanel)?.asked ?: rentalsIn?.second
    openRental(r, asked)
}

/** What the map shows of them: those of the list, or of the transit view. */
internal fun AppModel.rentalsShown(): Pair<List<Rental>, String?> {
    if (guidance.value != null) return emptyList<Rental>() to null
    val list = (stack.lastOrNull { it is RentalsPanel } as? RentalsPanel)?.rentals?.value
    val view = settings.value.view == org.beyondmaps.data.MapView.Transit
    return when (val p = panel) {
        // The one looked at is a pin of its own.
        is RentalPanel -> (list ?: mapRentals.takeIf { view }.orEmpty()).filter { it.id != p.rental.id } to null
        is RentalsPanel -> p.rentals.value.orEmpty() to null
        is AskPanel -> p.rentals to null
        else -> (if (view) mapRentals else emptyList()) to null
    }
}

/** The transit view of the map, from the scale of a street: what is in sight and a little around it, every two minutes. */
internal fun AppModel.loadMapRentals(area: Bounds) {
    val now = System.currentTimeMillis()
    val known = rentalsIn
    if (known != null && now - known.second < 120_000 && LatLon(area.south, area.west) in known.first && LatLon(area.north, area.east) in known.first) return
    val dy = (area.north - area.south) * 0.25
    val dx = (area.east - area.west) * 0.25
    val wide = Bounds(area.south - dy, area.west - dx, area.north + dy, area.east + dx)
    // An answer covers a few square kilometres at most.
    val km2 = (wide.north - wide.south) * 111.2 * (wide.east - wide.west) * 111.2 * cos(Math.toRadians((wide.north + wide.south) / 2))
    if (km2 > 12) return
    rentalsIn = wide to now
    viewModelScope.launch { attempt(12_000) { graph.transit.rentals(wide) }.onSuccess { mapRentals = it }.onFailure { rentalsIn = null } }
}

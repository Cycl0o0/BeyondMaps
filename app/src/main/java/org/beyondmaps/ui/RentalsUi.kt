package org.beyondmaps.ui

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import org.beyondmaps.R
import org.beyondmaps.Words
import org.beyondmaps.core.Fleet
import org.beyondmaps.core.Kind
import org.beyondmaps.core.Place
import org.beyondmaps.core.Rental
import org.beyondmaps.core.Rentals
import org.beyondmaps.core.Ride
import org.beyondmaps.core.TravelMode
import org.beyondmaps.ui.theme.Paper
import org.beyondmaps.ui.theme.Type
import org.beyondmaps.ui.theme.tints

// The shared bikes, scooters and cars: on the home card, around the person, and one station or spot.

/** `5 vélos électriques`, `2 trottinettes`. */
@Composable
fun fleetName(f: Fleet): String = pluralStringResource(
    when (f.ride) {
        Ride.Bike -> if (f.electric) R.plurals.rent_ebike else R.plurals.rent_bike
        Ride.CargoBike -> R.plurals.rent_cargo
        Ride.Scooter -> R.plurals.rent_scooter
        Ride.Moped -> if (f.electric) R.plurals.rent_emoped else R.plurals.rent_moped
        Ride.Car -> if (f.electric) R.plurals.rent_ecar else R.plurals.rent_car
        Ride.Other -> R.plurals.rent_other
    },
    f.count, f.count,
)

/** What a spot holds, in words; an empty station says it is, and how many places it has to leave one. */
@Composable
fun fleetText(r: Rental): String {
    val parts = r.fleet.map { fleetName(it) }.ifEmpty { listOf(fleetName(Fleet(r.ride, false, 0))) }
    return (parts + listOfNotNull(r.docks?.let { pluralStringResource(R.plurals.rent_docks, it, it) })).joinToString(" · ")
}

/** The disc of a shared vehicle: as on the map, white on black; quiet when there is none to take. */
@Composable
private fun RideDisc(ride: Ride, empty: Boolean = false) =
    if (empty) IconDisc(Icons.of(ride), ground = tints.fill, ink = tints.soft) else IconDisc(Icons.of(ride), ground = tints.black, ink = Paper)

/** A station by its name, vehicles in the street by their operator; then what is there, and whose it is. */
@Composable
internal fun RentalRow(model: AppModel, r: Rental, onClick: () -> Unit) {
    val t = tints
    ListRow(
        r.station ?: r.operator.name,
        under = { Under(listOfNotNull(fleetText(r), r.operator.name.takeIf { r.station != null }).joinToString(" · ")) },
        lead = { RideDisc(r.ride, empty = r.count == 0 || !r.open) },
        trailing = { model.graph.location.distanceTo(r.at)?.let { Text(model.graph.format.distance(it).toString(), style = Type.figures, color = t.soft) } },
        onClick = onClick,
    )
}

/** On the home card: the nearest of each operator and each sort, three at most. Nothing while it is asked for. */
@Composable
fun RentalsNearby(model: AppModel, home: HomePanel) {
    val all = home.rentals.value ?: return
    val here = model.fix.value?.position ?: return
    val near = Rentals.nearest(all, here).take(3)
    if (near.isEmpty()) return
    Column(Modifier.padding(top = 16.dp)) {
        Heading(stringResource(R.string.rentals), onClick = { model.openRentals() }) {
            home.rentalsAsked?.let { Text(age(it), style = Type.small, color = tints.soft) }
        }
        near.forEachIndexed { i, r ->
            if (i > 0) Rule(start = 73.dp)
            RentalRow(model, r) { model.openRental(r, home.rentalsAsked) }
        }
    }
}

@Composable
fun RentalsHead(model: AppModel, p: RentalsPanel) =
    TitleHead(stringResource(R.string.rentals), listOfNotNull(stringResource(R.string.rentals_within, model.graph.format.distance(RENTALS_AROUND_M.toDouble()).toString()), p.asked?.let { age(it) }).joinToString(" · "), onClose = { model.back() })

@Composable
fun RentalsBody(model: AppModel, p: RentalsPanel, padding: PaddingValues) {
    LazyColumn(contentPadding = padding) {
        when (val load = p.rentals) {
            Load.Busy -> item { WaitingRows(6) }
            is Load.Failed -> item { Notice(stringResource(Words.failureText(load.failure)), Modifier.padding(top = 8.dp), Icons.Offline, stringResource(R.string.retry)) { model.retry(p) } }
            is Load.Ready -> {
                val list = load.value.filter { it.count > 0 || it.docked }.take(60)
                if (list.isEmpty()) item { Notice(stringResource(R.string.rentals_none, model.graph.format.distance(RENTALS_AROUND_M.toDouble()).toString()), Modifier.padding(top = 8.dp), Icons.Bike) }
                itemsIndexed(list, key = { _, r -> r.id }) { i, r ->
                    if (i > 0) Rule(start = 73.dp)
                    RentalRow(model, r) { model.openRental(r, p.asked) }
                }
                if (list.isNotEmpty()) item { By() }
            }
        }
    }
}

@Composable
private fun By() = Text(stringResource(R.string.rentals_by), Modifier.padding(horizontal = 18.dp, vertical = 14.dp), style = Type.small, color = tints.soft)

@Composable
fun RentalHead(model: AppModel, p: RentalPanel) {
    val r = p.rental
    val under = listOfNotNull(r.operator.name.takeIf { r.station != null }, model.graph.location.distanceTo(r.at)?.let { model.graph.format.distance(it).toString() }, p.asked?.let { age(it) })
    TitleHead(r.station ?: r.operator.name, under.joinToString(" · ").ifEmpty { null }, onClose = { model.back() })
}

@Composable
fun RentalBody(model: AppModel, p: RentalPanel, padding: PaddingValues) {
    val r = p.rental
    val context = LocalContext.current
    LazyColumn(contentPadding = padding) {
        item("actions") {
            Row(Modifier.padding(horizontal = 14.dp, vertical = 4.dp), Arrangement.spacedBy(8.dp)) {
                val name = r.station ?: r.operator.name
                ActionButton(Icons.Walk, stringResource(R.string.directions), primary = true, weight = 1.35f) { model.directionsTo(Place(name, r.at, Kind.Place, null), TravelMode.Walk) }
                val link = r.link
                if (link != null) ActionButton(Icons.Open, stringResource(R.string.rent)) { context.open(Intent(Intent.ACTION_VIEW, link.toUri())) }
                else ActionButton(Icons.Search, stringResource(R.string.rent_find)) { context.open(Intent(Intent.ACTION_VIEW, "market://search?q=${android.net.Uri.encode(r.operator.name)}&c=apps".toUri())) }
            }
        }
        if (!r.open) item("closed") { Notice(stringResource(R.string.rental_closed), Modifier.padding(top = 10.dp), Icons.Closed) }
        item("fleet") {
            Column(Modifier.padding(top = 8.dp)) {
                for (f in r.fleet.ifEmpty { listOf(Fleet(r.ride, false, 0)) }) ListRow(fleetName(f), lead = { RideDisc(f.ride, empty = f.count == 0) })
                r.docks?.let { d -> ListRow(pluralStringResource(R.plurals.rent_docks, d, d), lead = { IconDisc(Icons.Parking, ground = tints.fill, ink = tints.tint) }) }
            }
        }
        r.address?.let { a -> item("address") { Text(a, Modifier.padding(horizontal = 18.dp, vertical = 6.dp), style = Type.body, color = tints.soft) } }
        if (r.station == null && r.docked.not()) item("street") { Text(stringResource(R.string.rental_street), Modifier.padding(horizontal = 18.dp, vertical = 6.dp), style = Type.body, color = tints.soft) }
        item("by") { By() }
    }
}

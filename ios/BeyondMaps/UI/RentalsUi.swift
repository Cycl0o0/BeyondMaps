import SwiftUI

// The shared bikes, scooters and cars: on the home card, around the person, and one station or spot.

/// `5 vélos électriques`, `2 trottinettes`.
func fleetName(_ f: Fleet) -> String {
    let key: Plurals = switch f.ride {
    case .Bike: f.electric ? .rent_ebike : .rent_bike
    case .CargoBike: .rent_cargo
    case .Scooter: .rent_scooter
    case .Moped: f.electric ? .rent_emoped : .rent_moped
    case .Car: f.electric ? .rent_ecar : .rent_car
    case .Other: .rent_other
    }
    return plural(key, f.count, f.count)
}

/// What a spot holds, in words; an empty station says it is, and how many places it has to leave one.
func fleetText(_ r: Rental) -> String {
    let parts = r.fleet.isEmpty ? [fleetName(Fleet(ride: r.ride, electric: false, count: 0))] : r.fleet.map(fleetName)
    return (parts + [r.docks.map { plural(.rent_docks, $0, $0) }].compactMap { $0 }).joined(separator: " · ")
}

/// The disc of a shared vehicle: as on the map, white on black; quiet when there is none to take.
private struct RideDisc: View {
    let ride: Ride
    var empty = false
    @Environment(\.tints) private var t

    var body: some View {
        if empty { IconDisc(Icons.of(ride), ground: t.fill, ink: t.soft) } else { IconDisc(Icons.of(ride), ground: t.black, ink: Paper) }
    }
}

/// A station by its name, vehicles in the street by their operator; then what is there, and whose it is.
struct RentalRow: View {
    let model: AppModel
    let r: Rental
    let onClick: () -> Void
    @Environment(\.tints) private var t

    var body: some View {
        ListRow(r.station ?? r.operator.name, action: onClick, under: {
            Under([fleetText(r), r.station != nil ? r.operator.name : nil].compactMap { $0 }.joined(separator: " · "))
        }, lead: {
            RideDisc(ride: r.ride, empty: r.count == 0 || !r.open)
        }, trailing: {
            if let d = model.graph.location.distanceTo(r.at) { Text(model.graph.format.distance(d).description).style(Type.figures).foregroundStyle(t.soft) }
        })
    }
}

/// On the home card: the nearest of each operator and each sort, three at most. Nothing while it is asked for.
struct RentalsNearby: View {
    let model: AppModel
    let home: HomePanel
    @Environment(\.tints) private var t

    var body: some View {
        if let all = home.rentals?.value, let here = model.fix.value?.position {
            let near = Rentals.nearest(all, here).take(3)
            if !near.isEmpty {
                VStack(spacing: 0) {
                    Heading(string(.rentals), action: { model.openRentals() }) {
                        if let asked = home.rentalsAsked {
                            TimelineView(.periodic(from: .now, by: 10)) { _ in Text(age(asked, .now())).style(Type.small).foregroundStyle(t.soft) }
                        }
                    }
                    ForEach(Array(near.enumerated()), id: \.element.id) { i, r in
                        if i > 0 { Rule(start: 73) }
                        RentalRow(model: model, r: r) { model.openRental(r, home.rentalsAsked) }
                    }
                }
                .padding(.top, 16)
            }
        }
    }
}

struct RentalsHead: View {
    let model: AppModel
    let p: RentalsPanel

    var body: some View {
        TimelineView(.periodic(from: .now, by: 10)) { _ in
            let under = [string(.rentals_within, model.graph.format.distance(Double(RENTALS_AROUND_M)).description), p.asked.map { age($0, .now()) }].compactMap { $0 }
            TitleHead(string(.rentals), under.joined(separator: " · "), onClose: { model.back() })
        }
    }
}

struct RentalsBody: View {
    let model: AppModel
    let p: RentalsPanel
    let padding: EdgeInsets

    var body: some View {
        LazyColumn(padding) {
            switch p.rentals {
            case .Busy: WaitingRows(count: 6)
            case .Failed(let failure): Notice(string(Words.failureText(failure)), icon: Icons.Offline, action: string(.retry)) { model.retry(p) }.padding(.top, 8)
            case .Ready(let all):
                let list = all.filter { $0.count > 0 || $0.docked }.take(60)
                if list.isEmpty { Notice(string(.rentals_none, model.graph.format.distance(Double(RENTALS_AROUND_M)).description), icon: Icons.Bike).padding(.top, 8) }
                ForEach(Array(list.enumerated()), id: \.element.id) { i, r in
                    if i > 0 { Rule(start: 73) }
                    RentalRow(model: model, r: r) { model.openRental(r, p.asked) }
                }
                if !list.isEmpty { By() }
            }
        }
    }
}

private struct By: View {
    @Environment(\.tints) private var t

    var body: some View {
        Text(string(.rentals_by)).style(Type.small).foregroundStyle(t.soft).padding(.horizontal, 18).padding(.vertical, 14)
    }
}

struct RentalHead: View {
    let model: AppModel
    let p: RentalPanel

    var body: some View {
        let r = p.rental
        TimelineView(.periodic(from: .now, by: 10)) { _ in
            let under = [r.station != nil ? r.operator.name : nil, model.graph.location.distanceTo(r.at).map { model.graph.format.distance($0).description }, p.asked.map { age($0, .now()) }].compactMap { $0 }
            TitleHead(r.station ?? r.operator.name, under.isEmpty ? nil : under.joined(separator: " · "), onClose: { model.back() })
        }
    }
}

struct RentalBody: View {
    let model: AppModel
    let p: RentalPanel
    let padding: EdgeInsets
    @Environment(\.tints) private var t

    var body: some View {
        let r = p.rental
        LazyColumn(padding) {
            WeightedRow(spacing: 8) {
                let name = r.station ?? r.operator.name
                ActionButton(Icons.Walk, string(.directions), primary: true, weight: 1.35) { model.directionsTo(Place(name: name, position: r.at, kind: .Place, service: nil), .Walk) }
                if let link = r.link {
                    ActionButton(Icons.Open, string(.rent)) { if let url = URL(string: link) { UIApplication.shared.open(url) } }
                } else {
                    ActionButton(Icons.Search, string(.rent_find)) {
                        if let url = URL(string: "itms-apps://search.itunes.apple.com/WebObjects/MZSearch.woa/wa/search?media=software&term=\(Query.encode(r.operator.name))") { UIApplication.shared.open(url) }
                    }
                }
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 4)
            if !r.open { Notice(string(.rental_closed), icon: Icons.Closed).padding(.top, 10) }
            VStack(spacing: 0) {
                ForEach(Array((r.fleet.isEmpty ? [Fleet(ride: r.ride, electric: false, count: 0)] : r.fleet).enumerated()), id: \.offset) { _, f in
                    ListRow(fleetName(f), lead: { RideDisc(ride: f.ride, empty: f.count == 0) })
                }
                if let d = r.docks { ListRow(plural(.rent_docks, d, d), lead: { IconDisc(Icons.Parking, ground: t.fill, ink: t.tint) }) }
            }
            .padding(.top, 8)
            if let a = r.address { Text(a).style(Type.body).foregroundStyle(t.soft).padding(.horizontal, 18).padding(.vertical, 6) }
            if r.station == nil && !r.docked { Text(string(.rental_street)).style(Type.body).foregroundStyle(t.soft).padding(.horizontal, 18).padding(.vertical, 6) }
            By()
        }
    }
}

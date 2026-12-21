import Foundation

// The shared bikes, scooters and cars: the part of AppModel that deals with them. Transitous reads the operators' own
// feeds; it is asked for what is around the person, and for what the map shows in its transit view.

/// How far around the person the home card looks.
let RENTALS_AROUND_M = 500

/// How far around a station the operators' feeds are asked for it.
private let STATION_AROUND_M = 120

extension AppModel {
    /// On the home card: asked again every two minutes, or 150 m further, while the card can be seen.
    func refreshRentals(_ home: HomePanel, _ here: LatLon) {
        let now = currentTimeMillis()
        if let last = rentalsAt, now - last.second < 120_000 && Geodesy.quick(last.first, here) < 150 { return }
        rentalsAt = Pair(here, now)
        let transit = graph.transit
        Task {
            guard let answer = try? await attempt(12_000, { try await transit.rentals(here, RENTALS_AROUND_M) }) else { return }
            switch answer {
            case .success(let list):
                home.rentals = .Ready(list)
                home.rentalsAsked = currentTimeMillis()
            case .failure(let e):
                if home.rentals?.value == nil { home.rentals = .Failed(e.failure) }
            }
        }
    }

    /// All that is around, the nearest first: what the home card already knows, when it is fresh and from here.
    func openRentals() {
        guard let here = fix.value?.position ?? map.center else { return }
        let p = RentalsPanel(here)
        let home = stack.first as? HomePanel
        let known = home?.rentals?.value
        let at = rentalsAt
        push(p)
        if let home, let known, let at, Geodesy.quick(at.first, here) < 100 && currentTimeMillis() - (home.rentalsAsked ?? 0) < 60_000 {
            p.rentals = .Ready(known.sortedBy { Geodesy.quick($0.at, here) })
            p.asked = home.rentalsAsked
        } else {
            loadRentals(p)
        }
    }

    func loadRentals(_ p: RentalsPanel) {
        let transit = graph.transit
        let around = p.around
        Task {
            guard let answer = try? await attempt(12_000, { try await transit.rentals(around, RENTALS_AROUND_M) }) else { return }
            switch answer {
            case .success(let list):
                p.rentals = .Ready(list.sortedBy { Geodesy.quick($0.at, around) })
                p.asked = currentTimeMillis()
            case .failure(let e):
                if p.rentals.value == nil { p.rentals = .Failed(e.failure) }
            }
        }
    }

    func retry(_ p: RentalsPanel) {
        p.rentals = .Busy
        loadRentals(p)
    }

    /// One station or spot; another one tapped on the map takes its place.
    func openRental(_ r: Rental, _ asked: Int?) {
        let next = RentalPanel(r, asked)
        if panel is RentalPanel { replace(next) } else { push(next) }
        map.goTo(r.at)
    }

    /// A station of shared bikes, touched on the map or found: what it holds now, from its operator's feed. What the home card
    /// or the transit view holds answers at once; else Transitous is asked around it. Without a station there: the place.
    func openStation(_ found: Found, move: Bool, nameless: Bool, replacing: Bool = false) {
        let at = found.best.position
        let name = nameless ? nil : found.best.name
        let now = currentTimeMillis()
        let home = stack.first as? HomePanel
        let inView = rentalsIn
        let known: [Pair<[Rental]?, Int?>] = [
            Pair(now - (home?.rentalsAsked ?? 0) < 120_000 ? home?.rentals?.value : nil, home?.rentalsAsked),
            Pair(inView.flatMap { now - $0.second < 120_000 && $0.first.contains(at) ? mapRentals : nil }, inView?.second),
        ]
        for k in known {
            guard let list = k.first, let r = Rentals.station(list, at, name) else { continue }
            if replacing { stack.removeLast() }
            return openRental(r, k.second)
        }
        let from = panel
        let transit = graph.transit
        Task {
            let all = (try? await attempt(3_000, { try await transit.rentals(at, STATION_AROUND_M) }))?.value
            // The person has gone elsewhere meanwhile.
            if panel !== from || guidance.value != nil { return }
            if replacing { stack.removeLast() }
            if let r = all.flatMap({ Rentals.station($0, at, name) }) { openRental(r, currentTimeMillis()) } else { showPlace(found, move: move, nameless: nameless) }
        }
    }

    /// A mark of the map.
    func openRentalMark(_ id: String) {
        if guidance.value != nil { return }
        let shown = rentalsShown().first
        guard let r = shown.first(where: { $0.id == id }) else { return }
        let asked = (panel as? RentalPanel)?.asked ?? (stack.last { $0 is RentalsPanel } as? RentalsPanel)?.asked ?? rentalsIn?.second
        openRental(r, asked)
    }

    /// What the map shows of them: those of the list, or of the transit view.
    func rentalsShown() -> Pair<[Rental], String?> {
        if guidance.value != nil { return Pair([], nil) }
        let list = (stack.last { $0 is RentalsPanel } as? RentalsPanel)?.rentals.value
        let view = settings.value.view == .Transit
        switch panel {
        // The one looked at is a pin of its own.
        case let p as RentalPanel: return Pair((list ?? (view ? mapRentals : [])).filter { $0.id != p.rental.id }, nil)
        case let p as RentalsPanel: return Pair(p.rentals.value ?? [], nil)
        case let p as AskPanel: return Pair(p.rentals, nil)
        default: return Pair(view ? mapRentals : [], nil)
        }
    }

    /// The transit view of the map, from the scale of a street: what is in sight and a little around it, every two minutes.
    func loadMapRentals(_ area: Bounds) {
        let now = currentTimeMillis()
        if let known = rentalsIn, now - known.second < 120_000 && known.first.contains(LatLon(area.south, area.west)) && known.first.contains(LatLon(area.north, area.east)) { return }
        let dy = (area.north - area.south) * 0.25
        let dx = (area.east - area.west) * 0.25
        let wide = Bounds(area.south - dy, area.west - dx, area.north + dy, area.east + dx)
        // An answer covers a few square kilometres at most.
        let km2 = (wide.north - wide.south) * 111.2 * (wide.east - wide.west) * 111.2 * cos((wide.north + wide.south) / 2 * .pi / 180)
        if km2 > 12 { return }
        rentalsIn = Pair(wide, now)
        let transit = graph.transit
        Task {
            guard let answer = try? await attempt(12_000, { try await transit.rentals(wide) }) else { return }
            switch answer {
            case .success(let list): mapRentals = list
            case .failure: rentalsIn = nil
            }
        }
    }
}

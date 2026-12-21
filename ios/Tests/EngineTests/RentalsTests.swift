import XCTest
@testable import Engine

/// What Transitous would say of the centre of Sainte-Lune, a made-up town (testdata/README.md): the town's bikes (Vélune),
/// scooters and bikes left in the street (Filante) or at their operator's spots (sillage), and shared cars (Carrosse).
final class RentalsTests: XCTestCase {
    private let all = Transitous.rentals(Testdata.answer("transit_rentals"))

    /// The city's bikes only count: each station holds what it says, by sort, and empty ones are kept to leave a bike.
    func testCityBikesAreTheirStationsCounts() throws {
        let bikes = all.filter { $0.operator.name == "Vélune" }
        XCTAssertEqual(bikes.count, 10)
        XCTAssertTrue(bikes.allSatisfy { $0.docked && $0.ride == .Bike })
        XCTAssertEqual(try XCTUnwrap(bikes.first { $0.station == "Place des Eclipses" }).fleet, [Fleet(ride: .Bike, electric: true, count: 5)])
        XCTAssertEqual(Set(try XCTUnwrap(bikes.first { $0.station == "Grande-Ourse" }).fleet), [Fleet(ride: .Bike, electric: false, count: 1), Fleet(ride: .Bike, electric: true, count: 1)])
        XCTAssertEqual(try XCTUnwrap(bikes.first { $0.station == "Port des Syzygies" }).count, 0)
    }

    /// A station of the map, or of a search, is the operator's station a few steps away, or a little further under its name.
    func testAStationOfTheMapIsItsOperatorsStation() throws {
        let square = try XCTUnwrap(all.first { $0.station == "Place des Eclipses" })
        XCTAssertEqual(Rentals.station(all, Geodesy.destination(square.at, 90.0, 12.0), nil), square)
        let further = Geodesy.destination(square.at, 90.0, 60.0)
        XCTAssertEqual(Rentals.station(all, further, "Vélune - Place des Éclipses"), square)
        XCTAssertNil(Rentals.station(all, further, nil))
        XCTAssertNil(Rentals.station(all, further, "Café du Quai"))
        XCTAssertNil(Rentals.station(all, LatLon(46.09, -0.46), nil))
        for w in ["bicycle-share", "Vélos en libre-service", "Bicycle Sharing Location", "Location de vélos"] { XCTAssertTrue(Rentals.isStation(w), w) }
        for w in [nil, "Café", "bicycle", "Parking vélos"] as [String?] { XCTAssertFalse(Rentals.isStation(w), w ?? "nil") }
    }

    /// Filante tells its vehicles one by one, and gives each of its parking spots a few more, as some operators do: the spots are left out.
    func testAnOperatorOfTheStreetIsItsVehicles() {
        let street = all.filter { $0.operator.name == "Filante sainte-lune" }
        XCTAssertTrue(street.allSatisfy { $0.station == nil && !$0.docked })
        // One that is reserved and one out of order are not for hire.
        XCTAssertEqual(street.sumOf { $0.count }, 43)
        // Those a few metres apart are one spot, scooters and bikes together: one walk.
        XCTAssertEqual(street.count, 14)
        XCTAssertTrue(street.indices.allSatisfy { a in !street.indices.contains { b in a != b && Geodesy.quick(street[a].at, street[b].at) < 25 } })
        XCTAssertTrue(street.contains { $0.fleet.count > 1 })
        XCTAssertEqual(Set(street.flatMap { r in r.fleet.map { $0.ride } }), [.Scooter, .Bike])
        XCTAssertTrue(street.allSatisfy { $0.link?.hasPrefix("https://go.filante.example.org/vehicles/") == true })
        // The operator's app opens on the vehicle: the link written for iPhones.
        XCTAssertTrue(street.allSatisfy { $0.link?.hasSuffix("?platform=ios") == true })
    }

    /// sillage's vehicles stand at its spots: a spot is shown with them, under its name when it has one, never its code.
    func testSpotsHoldTheirVehicles() throws {
        let spots = all.filter { $0.operator.name == "sillage" }
        XCTAssertEqual(spots.sumOf { $0.count }, 19)
        XCTAssertEqual(try XCTUnwrap(spots.first { $0.station == "Éclipses" }).count, 5)
        XCTAssertTrue(!spots.contains { $0.station?.contains("_") == true })
        XCTAssertTrue(spots.filter { $0.station != nil || $0.address != nil }.allSatisfy { $0.count > 0 })
    }

    /// Shared cars count by the cars listed at a station, not by the figure of the station: one says three, the other one.
    func testCarsAtTheirStations() throws {
        let cars = all.filter { $0.operator.name == "Carrosse Haute-Rive" }
        XCTAssertEqual(Set(cars.compactMap { $0.station }), ["Équinoxes", "Zénith"])
        XCTAssertTrue(cars.allSatisfy { $0.ride == .Car && $0.count == 2 })
        XCTAssertEqual(try XCTUnwrap(cars.first).link, "https://haute-rive.carrosse.example.org/")
    }

    func testTheNearestOfEachSort() throws {
        let here = LatLon(46.11853, -0.42932)
        let near = Rentals.nearest(all, here)
        XCTAssertEqual(near.count, near.map { $0.id }.distinct().count)
        // The town's bikes, the scooters and bikes of the street, those of the spots, the cars: six sorts, in fewer spots when one holds two.
        let sorts = Set(near.flatMap { r in r.fleet.map { Pair(r.operator.id, $0.ride) } })
        XCTAssertEqual(sorts, [Pair("Vélune", .Bike), Pair("Carrosse Haute-Rive", .Car), Pair("sillage", .Scooter), Pair("sillage", .Bike), Pair("Filante sainte-lune", .Scooter), Pair("Filante sainte-lune", .Bike)])
        XCTAssertTrue(near.count <= 6)
        let bike = try XCTUnwrap(near.first { $0.operator.name == "Vélune" })
        XCTAssertTrue(all.filter { $0.operator.name == "Vélune" && $0.count > 0 }.allSatisfy { Geodesy.quick($0.at, here) >= Geodesy.quick(bike.at, here) })
        XCTAssertFalse(near.contains { $0.count == 0 })
        XCTAssertEqual(near, near.sortedBy { Geodesy.quick($0.at, here) })
    }

    func testNamesThatAreCodes() {
        XCTAssertNil(Rentals.name("saintelune_parking_Arceau_20417_zidSIL01K4Q"))
        XCTAssertNil(Rentals.name("4512"))
        XCTAssertNil(Rentals.name(" "))
        XCTAssertEqual(Rentals.name("12 Rue de la Lune-Rousse (2)"), "12 Rue de la Lune-Rousse")
        XCTAssertEqual(Rentals.name("Zénith (Capitainerie)"), "Zénith (Capitainerie)")
        XCTAssertEqual(Rentals.name("Éclipses"), "Éclipses")
    }
}

import XCTest
@testable import Engine

/// Every service's routes, from answers made up in the format of each: from the quay of Sainte-Lune to its street of shops (testdata/README.md).
final class RoutesTests: XCTestCase {
    private typealias Source = RouteRepository.Source

    private func json(_ name: String) -> JSON { Testdata.answer(name) }

    private struct Words: TransitWords {
        func walkTo(_ place: String) -> String { "Walk to \(place)" }
        func take(_ line: String, _ towards: String?, _ from: String) -> String { "Take \(line) towards \(towards ?? "null") at \(from)" }
        func arriveAt(_ place: String) -> String { "Arrive at \(place)" }
        let start = "start"
        let destination = "destination"
    }

    private func request(_ mode: TravelMode, _ line: [LatLon]) -> RouteRequest { RouteRequest(stops: [line.first!, line.last!], mode: mode, language: "fr") }

    func testTomtomGoesByCarOnFootAndByBike() throws {
        for (name, mode) in [("tomtom_drive", TravelMode.Drive), ("tomtom_walk", .Walk), ("tomtom_cycle", .Cycle)] {
            let routes = try TomTomRouting.parse(json(name), mode)
            XCTAssertTrue((1...3).contains(routes.count), name)
            let r = routes.first!
            XCTAssertEqual(r.router, .TomTom)
            XCTAssertEqual(Geodesy.length(r.geometry), r.distanceM, accuracy: r.distanceM * 0.05, name)
            XCTAssertEqual(r.steps.first!.maneuver.type, "depart")
            XCTAssertEqual(r.steps.last!.maneuver.type, "arrive")
            XCTAssertEqual(r.steps.sumOf { $0.distanceM }, r.distanceM, accuracy: 5.0, name)
            XCTAssertTrue(r.steps.allSatisfy { !$0.instruction.isBlank })
        }
        let drive = try TomTomRouting.parse(json("tomtom_drive"), .Drive).first!
        XCTAssertNotNil(drive.typicalS)
        XCTAssertTrue(!drive.summary.isEmpty)
    }

    func testEsriOnFootAndByCar() throws {
        let walks = try EsriRouting.parse(json("esri_walk"), .Walk)
        XCTAssertEqual(walks.count, 1)
        let walk = walks[0]
        XCTAssertEqual(walk.router, .Esri)
        XCTAssertEqual(walk.durationS, 21.0 * 60, accuracy: 60.0)
        XCTAssertEqual(walk.distanceM, 1_734.0, accuracy: 5.0)
        XCTAssertEqual(Geodesy.length(walk.geometry), walk.distanceM, accuracy: walk.distanceM * 0.05)
        XCTAssertEqual(walk.steps.first!.maneuver.type, "depart")
        XCTAssertEqual(walk.steps.last!.maneuver.type, "arrive")
        // Each direction where the length of those before it ends: the last one at the end of the line.
        XCTAssertTrue(Geodesy.quick(walk.steps.last!.at, walk.geometry.last!) < 40)
        XCTAssertTrue(!walk.steps.contains { $0.instruction.contains("Location") })
        let drives = try EsriRouting.parse(json("esri_drive"), .Drive)
        XCTAssertEqual(drives.count, 1)
        let drive = drives[0]
        XCTAssertTrue((240.0...1_200.0).contains(drive.durationS))
        XCTAssertTrue(drive.steps.count >= 4)
    }

    func testHereByPublicTransport() throws {
        let routes = try HereRouting.transitRoutes(json("here_transit"), Words())
        XCTAssertTrue(routes.count >= 2)
        for r in routes {
            XCTAssertEqual(r.router, .Here)
            XCTAssertEqual(r.mode, .Transit)
            XCTAssertEqual(r.legs.first!.from.name, "start")
            XCTAssertEqual(r.legs.last!.to.name, "destination")
            XCTAssertTrue(r.arrival! > r.departure!)
            XCTAssertEqual(r.steps.count, r.legs.count + 1)
        }
        let tram = routes.first!.legs.first { !$0.isWalk }!
        XCTAssertEqual(tram.line, "T1")
        XCTAssertEqual(tram.mode, "TRAM")
        XCTAssertEqual(tram.kind, .Tram)
        XCTAssertNotNil(tram.color)
        XCTAssertTrue(!tram.stops.isEmpty)
        XCTAssertTrue(tram.geometry.count > 2)
    }

    func testTheSameWayOnceWithWhatEachServiceSays() throws {
        let tomtom = try TomTomRouting.parse(json("tomtom_drive"), .Drive)
        let first = tomtom.first!
        let asked = request(.Drive, first.geometry)
        let alone = RouteRepository.merge([Source(.TomTom): tomtom], asked).count
        // The same way as another service draws it, some ten meters aside, a minute longer.
        let aside = first.copy { r in
            r.router = .Esri
            r.durationS = first.durationS + 60
            r.geometry = first.geometry.map { LatLon($0.lat + 0.00008, $0.lon) }
        }
        let merged = RouteRepository.merge([Source(.Esri): [aside], Source(.TomTom): tomtom], asked)
        XCTAssertEqual(merged.count, alone)
        let way = merged.first { $0.geometry == first.geometry }!
        XCTAssertEqual(way.said.map { $0.router }, [.TomTom, .Esri])
        XCTAssertEqual(way.said.last!.durationS, first.durationS + 60, accuracy: 0.1)
        // A way elsewhere is another.
        let elsewhere = first.copy { r in
            r.router = .Esri
            r.geometry = first.geometry.map { LatLon($0.lat + 0.01, $0.lon) }
        }
        XCTAssertEqual(RouteRepository.merge([Source(.TomTom): tomtom, Source(.Esri): [elsewhere]], asked).count, alone + 1)
        XCTAssertTrue(RouteRepository.merge([Source(.TomTom): tomtom], asked).zipWithNext().allSatisfy { a, b in a.durationS <= b.durationS })
    }

    func testTheQuietWayByBikeComesAfterOrIsOneOfThem() throws {
        let bike = try TomTomRouting.parse(json("tomtom_cycle"), .Cycle)
        let asked = request(.Cycle, bike.first!.geometry)
        let same = bike.first!.copy { r in
            r.router = .Valhalla
            r.quiet = true
        }
        XCTAssertTrue(RouteRepository.merge([Source(.TomTom): bike, Source(.Valhalla, quiet: true): [same]], asked).first { $0.geometry == bike.first!.geometry }!.quiet)
        let elsewhere = bike.first!.copy { r in
            r.router = .Valhalla
            r.quiet = true
            r.distanceM = bike.first!.distanceM * 1.1
            r.geometry = bike.first!.geometry.map { LatLon($0.lat + 0.01, $0.lon) }
        }
        let merged = RouteRepository.merge([Source(.TomTom): bike, Source(.Valhalla, quiet: true): [elsewhere]], asked)
        XCTAssertEqual(merged.filter { $0.quiet }.count, 1)
        XCTAssertTrue(merged.last!.quiet)
    }

    func testTheSameTripByPublicTransportOnce() throws {
        let here = try HereRouting.transitRoutes(json("here_transit"), Words())
        let trip = here.first!
        let asked = request(.Transit, trip.geometry)
        let transitous = trip.copy { r in
            r.router = .Transitous
            r.departure = trip.departure!.plusSeconds(60)
            r.arrival = trip.arrival!.plusSeconds(60)
        }
        let merged = RouteRepository.merge([Source(.Here): here, Source(.Transitous): [transitous]], asked)
        XCTAssertEqual(merged.first { $0.router == .Transitous }!.said.map { $0.router }, [.Transitous, .Here])
        XCTAssertEqual(merged.count, here.count)
    }
}

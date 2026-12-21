import XCTest
@testable import Engine

/// The places of HERE's and TomTom's maps, from the tiles made up around the church of Sainte-Lune (PointTest), each once.
final class MapPlacesTests: XCTestCase {
    private let point = LatLon(46.11799, -0.42984)

    private func places(_ service: Service, _ name: String) -> [Place] {
        let bytes = Testdata.bytes("tiles/\(name).mvt")
        return Surroundings.places(service, try! VectorTile.read(bytes, ["pois", "poi"]), Mercator.tile(point, 17), "fr")
    }

    private lazy var here = places(.Here, "here")
    private lazy var tomtom = places(.TomTom, "tomtom")
    private lazy var merged = MapPlaces.merge([.Here: here, .TomTom: tomtom])

    func testAPlaceBothKnowIsThereOnce() throws {
        XCTAssertTrue(merged.contains { $0.services.count == 2 })
        XCTAssertTrue(merged.count < here.count + tomtom.count)
        // No place stays twice under the same name a few steps apart.
        for (i, a) in merged.enumerated() { for (j, b) in merged.enumerated() where i != j && a.best.name == b.best.name { XCTAssertTrue(Geodesy.quick(a.best.position, b.best.position) > 30, a.best.name) } }
        // Those both know go first when there is no room for all.
        let both = try XCTUnwrap(merged.first { $0.services.count == 2 })
        if let one = merged.first(where: { $0.services.count == 1 && $0.best.kind == both.best.kind }) { XCTAssertTrue(MapPlaces.rank(both) > MapPlaces.rank(one)) }
    }

    func testWhatMapboxDrawsIsLeftToIt() throws {
        let f = try XCTUnwrap(merged.first)
        XCTAssertTrue(MapPlaces.without([f], [Pair(f.best.name, f.best.position)], 17.0).isEmpty)
        // Another name in its room: at zoom 17, 20 m away; up close, there is room for both.
        let beside = Geodesy.destination(f.best.position, 90.0, 20.0)
        XCTAssertTrue(MapPlaces.without([f], [Pair("Tout autre chose", beside)], 17.0).isEmpty)
        XCTAssertEqual(MapPlaces.without([f], [Pair("Tout autre chose", beside)], 20.0).count, 1)
        XCTAssertEqual(MapPlaces.without([f], [Pair(f.best.name, Geodesy.destination(f.best.position, 0.0, 300.0))], 17.0).count, 1)
    }

    func testOnlyFromAStreetsScale() throws {
        let street = try XCTUnwrap(MapPlaces.tilesOf(Bounds(46.1167, -0.4317, 46.1192, -0.4277)))
        XCTAssertTrue((1...4).contains(street.count) && street.allSatisfy { $0.z == 16 })
        XCTAssertNil(MapPlaces.tilesOf(Bounds(46.08, -0.50, 46.16, -0.35)))
    }

    /// The places the four services give around two streets of Sainte-Lune, one of shops and a quiet one: tiles of zoom 16, made up in the format of each.
    private func bytes(_ name: String) -> Data { Testdata.bytes("tiles/\(name).mvt") }

    private func around(_ name: String, _ at: LatLon) -> [Service: [Place]] {
        let t = Mercator.tile(at, 16)
        return Dictionary(uniqueKeysWithValues: [(Service.Here, "here"), (.TomTom, "tomtom"), (.Esri, "esri")].map { s, file in
            (s, try! MapPlaces.read(s, bytes("\(name)-\(file)"), Tile(16, t.x, t.y), "fr"))
        })
    }

    private func mapboxAround(_ name: String, _ at: LatLon) -> [MapboxPlace] {
        let t = Mercator.tile(at, 16)
        return try! MapPlaces.readMapbox(bytes("\(name)-mapbox"), Tile(16, t.x, t.y), "fr")
    }

    private lazy var shops = around("cometes", LatLon(46.12475, -0.43167))
    private lazy var quiet = around("noctiluques", LatLon(46.12855, -0.43214))
    private lazy var shopsMapbox = mapboxAround("cometes", LatLon(46.12475, -0.43167))
    private lazy var quietMapbox = mapboxAround("noctiluques", LatLon(46.12855, -0.43214))

    private func single<T>(_ list: [T]) -> T? { list.count == 1 ? list[0] : nil }

    func testEsriGivesFoursquaresPlacesWithTheirKinds() throws {
        let esri = try XCTUnwrap(shops[.Esri])
        XCTAssertTrue(esri.count > 50, "\(esri.count)")
        XCTAssertEqual(try XCTUnwrap(esri.first { $0.name == "Au Croissant de Lune cours des Trois-Comètes" }).kind, .Bakery)
        XCTAssertEqual(try XCTUnwrap(esri.first { $0.name == "Pharmacie des Trois-Comètes" }).kind, .Pharmacy)
        XCTAssertEqual(try XCTUnwrap(esri.first { $0.name == "Le Nadir" }).kind, .Food)
        // Stops are left to Mapbox's map, and a car rental is no sport.
        XCTAssertFalse(try XCTUnwrap(quiet[.Esri]).contains { $0.name.hasPrefix("Orbite") || $0.name.hasPrefix("Station Noctiluques") })
        XCTAssertEqual(Kind.of("food_and_drinks_shop"), .Grocery)
        XCTAssertEqual(Kind.of("transport hub"), .Place)
    }

    func testOneShopUnderThreeServicesIsOnePlace() throws {
        let merged = MapPlaces.merge(shops)
        let bakery = try XCTUnwrap(single(merged.filter { f in f.by.values.contains { $0.name == "Au Croissant de Lune cours des Trois-Comètes" } }))
        XCTAssertEqual(Set(bakery.by.keys), [.Here, .TomTom, .Esri])
        // TomTom lists the café twice, the second time as « L'Heure Bleue Café ».
        XCTAssertEqual(merged.filter { f in f.by.values.contains { $0.name.hasPrefix("L'Heure Bleue") } }.count, 1)
    }

    func testAPlaceMapboxKnowsIsOnceAndUnderItsName() {
        // « Tacos comète » on Mapbox's map; « Tac'Oz Comète Vieux-Port » for HERE, « Tac'Oz Comète Sainte-Lune Vieux-Port » for TomTom.
        let merged = MapPlaces.merge(shops)
        XCTAssertEqual(merged.filter { f in f.by.values.contains { $0.name.hasPrefix("Tac'Oz") } }.count, 1)
        // « Résidence Séléné Sainte-Lune » on Mapbox's map; « Séléné » for HERE, « Sarl Séléné » for TomTom.
        let homes = MapPlaces.merge(quiet)
        var ours = [Double]()
        for zoom in [16.6, 17.2, 17.8, 18.4, 19.0, 19.8] {
            let shown = MapPlaces.shown(merged, shopsMapbox, zoom)
            XCTAssertFalse(shown.contains { $0.best.name.hasPrefix("Tac'Oz") }, "\(zoom)")
            if let it = shown.first(where: { f in f.by.values.contains { $0.name.hasPrefix("Tac'Oz") } }) {
                XCTAssertEqual(it.best.name, "Tacos comète")
                ours.append(zoom)
            }
            let near = MapPlaces.shown(homes, quietMapbox, zoom)
            XCTAssertFalse(near.contains { $0.best.name.folded().contains("selene") && $0.best.name != "Résidence Séléné Sainte-Lune" }, "\(zoom)")
        }
        // Mapbox leaves it out where the theatre's name takes its room: there it is ours to show, under Mapbox's name.
        XCTAssertEqual(ours, [17.2])
        // Up close Mapbox has room for it, and writes it itself.
        XCTAssertFalse(MapPlaces.shown(merged, shopsMapbox, 19.8).contains { f in f.by.values.contains { $0.name.hasPrefix("Tac'Oz") } })
        // What it does not know is shown where there is room: more up close.
        let far = MapPlaces.shown(merged, shopsMapbox, 16.6).count
        let close = MapPlaces.shown(merged, shopsMapbox, 19.0).count
        XCTAssertTrue(far >= 1 && far < close && close >= 5 && close < merged.count, "\(far) then \(close) of \(merged.count)")
    }

    func testTheNamesMapboxWritesKeepTheirRoom() throws {
        let f = try XCTUnwrap(MapPlaces.merge(shops).first { $0.best.name == "Maison Cassiopée" })
        let near = MapboxPlace(names: ["Tout autre chose"], position: Geodesy.destination(f.best.position, 90.0, 5.0), rank: 1, size: 16, group: "food_and_drink")
        XCTAssertTrue(MapPlaces.shown([f], [near], 17.0).isEmpty)
        XCTAssertEqual(MapPlaces.shown([f], [near.copy { $0.position = Geodesy.destination(f.best.position, 90.0, 300.0) }], 17.0).count, 1)
        // One it would not write at this zoom leaves the room: Standard writes a place to eat of rank 6 only from zoom 18.
        XCTAssertEqual(MapPlaces.shown([f], [near.copy { $0.rank = 6 }], 17.0).count, 1)
        XCTAssertTrue(MapPlaces.shown([f], [near.copy { $0.rank = 6 }], 18.0).isEmpty)
        XCTAssertTrue(MapPlaces.drawable(near.copy { $0.rank = 5 }, 17.0) && !MapPlaces.drawable(near.copy { $0.rank = 6 }, 17.9))
    }

    func testNamesWrittenOtherwiseAreAlike() {
        XCTAssertEqual(Agreement.similarity("Tacos comète", "Tac'Oz Comète Vieux-Port"), 1.0, accuracy: 0.0)
        XCTAssertEqual(Agreement.similarity("Résidence Séléné Sainte-Lune", "Séléné"), 1.0, accuracy: 0.0)
        XCTAssertEqual(Agreement.similarity("Lunaburger Sainte-Lune Noctiluques", "Luna Burger"), 1.0, accuracy: 0.0)
        XCTAssertEqual(Agreement.similarity("Les trois comètes", "Épicerie Les 3 Comètes"), 1.0, accuracy: 0.0)
        XCTAssertTrue(Agreement.similarity("Luna Pizza", "Le four à pizza") < 0.6)
        XCTAssertTrue(Agreement.similarity("Le Petit Zénith", "Le Noctambule") < 0.6)
        XCTAssertTrue(Agreement.similarity("Tacos comète", "Tacos Food Market") < 0.6)
    }

    func testWordsAreReadAsKinds() {
        XCTAssertEqual(Kind.of("restaurant"), .Food)
        XCTAssertEqual(Kind.of("clothes"), .Shop)
        XCTAssertEqual(Kind.of("clothing_shop"), .Shop)
        XCTAssertEqual(Kind.of("clinic"), .Health)
        XCTAssertEqual(Kind.of("barber"), .Place)
        XCTAssertEqual(Kind.of("estate_agent"), .Place)
        XCTAssertEqual(Kind.of("bicycle_rental"), .Place)
    }
}

private extension MapboxPlace {
    func copy(_ change: (inout MapboxPlace) -> Void) -> MapboxPlace {
        var copy = self
        change(&copy)
        return copy
    }
}

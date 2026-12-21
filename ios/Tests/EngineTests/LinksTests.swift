import XCTest
@testable import Engine

final class LinksTests: XCTestCase {
    private let town = LatLon(46.1180, -0.4298)

    func testLinks() {
        func target(_ text: String) -> LinkTarget? { Links.parse(text) }
        XCTAssertEqual(target("geo:46.1180,-0.4298"), LinkTarget(position: town))
        XCTAssertEqual(target("geo:46.1180,-0.4298,12;u=35?z=17")?.zoom, 17.0)
        XCTAssertEqual(target("geo:0,0?q=46.1185,-0.4290(Place%20des%20%C3%89clipses)"), LinkTarget(position: LatLon(46.1185, -0.4290), query: "Place des Éclipses"))
        XCTAssertEqual(target("geo:0,0?q=Halle+aux+Com%C3%A8tes,+Sainte-Lune"), LinkTarget(query: "Halle aux Comètes, Sainte-Lune"))
        XCTAssertNil(target("geo:95,0"))
        XCTAssertNil(target("geo:"))
        XCTAssertEqual(target("https://www.google.com/maps/@46.1180,-0.4298,15z"), LinkTarget(position: town, zoom: 15.0))
        let place = target("https://www.google.com/maps/place/Place+des+%C3%89clipses,+96100+Sainte-Lune/@46.1181,-0.4300,17z/data=!3m1!4b1!4m6!3m5!1s0x0:0x0!8m2!3d46.1179912!4d-0.4298388!16s")
        XCTAssertEqual(place?.position, LatLon(46.1179912, -0.4298388))
        XCTAssertEqual(place?.query, "Place des Éclipses, 96100 Sainte-Lune")
        XCTAssertEqual(target("https://maps.google.com/?q=46.1180,-0.4298")?.position, town)
        XCTAssertEqual(target("https://www.google.com/maps/search/?api=1&query=Halle%20aux%20Com%C3%A8tes")?.query, "Halle aux Comètes")
        let way = target("https://www.google.com/maps/dir/?api=1&origin=Sainte-Lune&destination=46.12,-0.43&travelmode=transit")
        XCTAssertEqual(way, LinkTarget(position: LatLon(46.12, -0.43), directions: true, mode: .Transit, from: "Sainte-Lune"))
        XCTAssertEqual(target("https://www.google.fr/maps/dir/Halle+aux+Com%C3%A8tes/Place+des+%C3%89clipses/@46.12,-0.43,15z/data=!3m1"), LinkTarget(query: "Place des Éclipses", directions: true, from: "Halle aux Comètes"))
        XCTAssertEqual(target("google.navigation:q=46.12,-0.43&mode=w"), LinkTarget(position: LatLon(46.12, -0.43), directions: true, mode: .Walk))
        XCTAssertTrue(Links.isShort("https://maps.app.goo.gl/AbCdEf123"))
        XCTAssertFalse(Links.isShort("https://www.google.com/maps/@1,2,3z"))
        XCTAssertEqual(target("https://maps.apple.com/?ll=46.1180,-0.4298&q=Sainte-Lune&z=14"), LinkTarget(position: town, zoom: 14.0, query: "Sainte-Lune"))
        XCTAssertEqual(target("https://maps.apple.com/?address=Place%20des%20%C3%89clipses,%20Sainte-Lune")?.query, "Place des Éclipses, Sainte-Lune")
        XCTAssertEqual(target("https://maps.apple.com/place?coordinate=46.12,-0.43&name=Zodiaque"), LinkTarget(position: LatLon(46.12, -0.43), query: "Zodiaque"))
        XCTAssertEqual(target("https://www.openstreetmap.org/#map=16/46.1180/-0.4298"), LinkTarget(position: town, zoom: 16.0))
        XCTAssertEqual(target("https://www.openstreetmap.org/?mlat=46.12&mlon=-0.43#map=12/46.1/-0.4"), LinkTarget(position: LatLon(46.12, -0.43), zoom: 12.0))
        XCTAssertNil(target("https://example.com/?q=46.12,-0.43"))
        XCTAssertNil(target("not a link"))
        for style in Links.Style.allCases { XCTAssertEqual(target(Links.write(style, LatLon(46.1180123, -0.4298), "Café du Quai"))?.position, LatLon(46.118012, -0.4298)) }
        XCTAssertEqual(Links.find("Place des Éclipses\nhttps://maps.app.goo.gl/x1"), "https://maps.app.goo.gl/x1")
    }
}

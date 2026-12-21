import XCTest
@testable import Engine

final class AlertsTests: XCTestCase {
    private let paris = ZoneId.of("Europe/Paris")!
    private let all: [(town: String, lines: [String], alert: Alert)] = Testdata.answer("alerts").list.map { o in
        func s(_ k: String) -> String? { o[k].content }
        return (s("town")!, o["lines"].list.map { $0.content! }, Alert(
            title: Alerts.title(s("headerText")!), text: Alerts.plain(s("descriptionText")!), effect: s("effect"), cause: s("cause"),
            periods: o["impactPeriod"].list.map { p in Alert.Period(from: p["start"].content.flatMap(Instant.parse), to: p["end"].content.flatMap(Instant.parse)) }
        ))
    }

    private let evening = Instant.parse("2026-12-17T21:00:00Z")!

    private func concern(_ title: String, _ stops: [String], _ headsign: String? = nil, from: Instant? = nil) -> Concern? {
        let from = from ?? evening
        return Alerts.concern(all.first { $0.alert.title.contains(title) }!.alert, Alerts.Ride(stops, headsign, from, from.plusSeconds(1200)), paris)
    }

    /// Some thirty messages of three made-up networks, on one evening (testdata/README.md): only what is about the whole line, and now, is for anyone.
    func testMostMessagesAreForOthers() {
        let here = all.filter { Alerts.concern($0.alert, Alerts.Ride(["Nulle Part Ici"], nil, evening, evening.plusSeconds(1200)), paris) == .Here }
        XCTAssertEqual(here.map(\.alert.title), ["Courses non assurées", "Grève du 17/12"])
    }

    func testAStopOfTheRideBringsItsMessage() {
        XCTAssertEqual(concern("Report de l'arrêt Lavoir", ["Nadir", "Lavoir"]), .Here)
        XCTAssertEqual(concern("itinéraire scindé", ["Zénith", "Aurore"]), .Here)
        XCTAssertEqual(concern("Tram T1 : perturbations", ["Perséides", "Voie Lactée"]), .Here)
        XCTAssertEqual(concern("Tram T1 : perturbations", ["Port des Syzygies", "Éclipses"]), .Aside)
        // A strike at one end of the line: the rest of it runs as usual, the message says so.
        XCTAssertEqual(concern("Ligne R2 : grève locale", ["Gare de Sainte-Lune", "Les Quatre-Vents"]), .Aside)
        XCTAssertEqual(concern("Ligne R2 : grève locale", ["Les Quatre-Vents", "Val-d'Aurore", "Clair-de-Terre"]), .Here)
        // Lifts out of order change nothing to when one arrives.
        XCTAssertEqual(concern("ASCENSEURS", ["Éclipses", "Marées"]), .Aside)
    }

    func testTheOtherWayIsNotOurs() {
        let moved = "Arrêt Éclipses déplacé"
        XCTAssertEqual(concern(moved, ["Marées", "Éclipses"], "Observatoire"), .Here)
        XCTAssertEqual(concern(moved, ["Éclipses", "Marées"], "Port des Syzygies"), .Aside)
        XCTAssertEqual(concern("Bus 12", ["Zénith", "Apogée"], "Gare de Sainte-Lune"), .Here)
        XCTAssertEqual(concern("Bus 12", ["Apogée", "Zénith"], "Capitainerie"), .Aside)
        // To the terminus is only how the way is called: it says nothing of that stop.
        XCTAssertEqual(concern("Bus 12", ["Capitainerie", "Gare de Sainte-Lune"], "Gare de Sainte-Lune"), .Aside)
    }

    func testEachAtItsTime() {
        XCTAssertEqual(concern("Grève du 19/12", ["Grand Quai"]), .Later)
        XCTAssertEqual(concern("Manifestations 19/12", ["Sémaphore"]), .Later)
        XCTAssertEqual(concern("Vacances 2026", ["Gare de Sainte-Lune"]), .Later)
        // The last trains of the week: before half past eleven they run, after it they do not.
        let works = "R2 : Sainte-Lune ↔ Clair-de-Terre 07/12-01/01"
        XCTAssertEqual(concern(works, ["Gare de Sainte-Lune", "Clair-de-Terre"]), .Later)
        XCTAssertEqual(concern(works, ["Gare de Sainte-Lune", "Clair-de-Terre"], from: Instant.parse("2026-12-17T22:40:00Z")), .Here)
        // Over.
        XCTAssertEqual(concern("Grève du 17/12", ["Grand Quai"], from: Instant.parse("2026-12-18T08:00:00Z")), nil)
        // On Saturdays, and the 17th is a Thursday.
        XCTAssertEqual(concern("Marché des Marées", ["Marées"]), .Aside)
    }

    func testOneMessageOnceAndOursFirst() {
        // The ten messages of one tram line of Port-Solstice.
        let line = all.filter { $0.lines.contains("B") && $0.town == "Port-Solstice" }.map(\.alert)
        XCTAssertEqual(line.count, 10)
        let told = Alerts.sort(line + line, Alerts.Ride(["Grand Quai", "Sémaphore"], nil, evening, evening.plusSeconds(600)), paris)
        XCTAssertEqual(told.count, line.count)
        XCTAssertEqual(told.first?.alert.title, "Grève du 17/12")
        XCTAssertEqual(told.map(\.concern), [.Here] + Array(repeating: Concern.Later, count: line.count - 1))
    }

    func testWebPagesAreReadAsText() {
        XCTAssertEqual(Alerts.plain("<p>Ligne R2 - l&#8217;offre<br><br>Pr&#233;voir&nbsp;3 trains sur 4</p>"), "Ligne R2 - l’offre\nPrévoir 3 trains sur 4")
        XCTAssertEqual(Alerts.plain("<ul><li>Ligne A</li><li>Ligne&#32;B</li></ul>"), "• Ligne A\n• Ligne B")
        XCTAssertEqual(Alerts.plain("Sainte-Lune <-> Clair-de-Terre &amp; Port-Solstice"), "Sainte-Lune ↔ Clair-de-Terre & Port-Solstice")
        XCTAssertEqual(Alerts.title("🟠 Manifestations 19/12 : perturbations ⚠️"), "Manifestations 19/12 : perturbations")
        XCTAssertEqual(Alerts.plain("&inconnu;"), "&inconnu;")
    }
}

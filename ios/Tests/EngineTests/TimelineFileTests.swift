import XCTest
@testable import Engine

/// Histories brought from elsewhere. The shapes are those of Google's exports; the places are made up.
final class TimelineFileTests: XCTestCase {
    private func read(_ text: String) throws -> ([Mark], [Remark]) {
        var marks = [Mark]()
        var remarks = [Remark]()
        try TimelineFile.read(InputStream(data: Data(text.utf8))) { marks += $0.marks; remarks += $0.remarks }
        return (marks, remarks)
    }

    private func ms(_ t: String) -> Int { Instant.parse(t)!.toEpochMilli() }

    func testAndroidExport() throws {
        let (marks, remarks) = try read(#"""
            {"semanticSegments": [
              {"startTime": "2024-06-17T08:00:00.000+02:00", "endTime": "2024-06-17T10:00:00.000+02:00",
               "timelinePath": [{"point": "46.1178°, -0.4292°", "time": "2024-06-17T09:31:00.000+02:00"}, {"point": "46.1190°, -0.4200°", "time": "2024-06-17T09:40:00.000+02:00"}]},
              {"startTime": "2024-06-17T08:00:00.000+02:00", "endTime": "2024-06-17T09:30:00.000+02:00", "startTimeTimezoneUtcOffsetMinutes": 120,
               "visit": {"hierarchyLevel": 0, "probability": 0.9, "topCandidate": {"placeId": "x\"}]{[", "semanticType": "HOME", "probability": 0.9, "placeLocation": {"latLng": "46.1178°, -0.4292°"}}}},
              {"startTime": "2024-06-17T09:30:00.000+02:00", "endTime": "2024-06-17T09:50:00.000+02:00",
               "activity": {"start": {"latLng": "46.1178°, -0.4292°"}, "end": {"latLng": "46.1200°, -0.4100°"}, "distanceMeters": 1540.2, "topCandidate": {"type": "IN_TRAM", "probability": 0.7}}},
              {"startTime": "2024-06-17T00:00:00.000+02:00", "endTime": "2024-06-18T00:00:00.000+02:00", "timelineMemory": {"trip": {"distanceFromOriginKms": 12}}}
             ],
             "rawSignals": [{"position": {"LatLng": "46.1201°, -0.4101°", "accuracyMeters": 13, "altitudeMeters": 60.5, "source": "WIFI", "timestamp": "2024-06-17T10:05:00.000+02:00", "speedMetersPerSecond": 0.0}}, {"wifiScan": {"deliveryTime": "x"}}],
             "userLocationProfile": {"frequentPlaces": [{"placeId": "y", "placeLocation": "1.0°, 2.0°"}]}}
            """#)
        XCTAssertEqual(remarks.map(\.travel), [.Transit])
        XCTAssertEqual(remarks.count, 1)
        XCTAssertEqual(remarks.first?.from, ms("2024-06-17T07:30:00Z"))
        XCTAssertTrue(marks.contains { $0.time == ms("2024-06-17T07:31:00Z") && $0.at == LatLon(46.1178, -0.4292) })
        let signals = marks.filter { $0.time == ms("2024-06-17T08:05:00Z") }
        XCTAssertEqual(signals.count, 1)
        let signal = try XCTUnwrap(signals.first)
        XCTAssertEqual(signal.accuracyM, 13)
        XCTAssertEqual(signal.altitudeM, 60.5)
        // Read as a day: the visit, then the tram.
        let told = Journal.read(marks)
        XCTAssertTrue(told.first.map { $0 is Stay && $0.from == ms("2024-06-17T06:00:00Z") } == true && told.contains { $0 is Move }, "\(told)")
    }

    func testIosExport() throws {
        let (marks, remarks) = try read(#"""
            [
                {"endTime": "2024-06-17T10:15:00.000+02:00", "startTime": "2024-06-17T08:15:00.000+02:00", "visit": {"topCandidate": {"semanticType": "Work", "placeLocation": "geo:46.117800,-0.429200"}}},
                {"endTime": "2024-06-17T10:45:00.000+02:00", "startTime": "2024-06-17T10:15:00.000+02:00", "activity": {"start": "geo:46.1178,-0.4292", "end": "geo:46.1300,-0.4100", "topCandidate": {"type": "walking"}, "distanceMeters": "2000.0"}},
                {"endTime": "2024-06-17T12:00:00.000+02:00", "startTime": "2024-06-17T10:00:00.000+02:00", "timelinePath": [{"point": "geo:46.1210,-0.4250", "durationMinutesOffsetFromStartTime": "20"}]}
            ]
            """#)
        XCTAssertEqual(remarks.map(\.travel), [.Walk])
        XCTAssertTrue(marks.contains { $0.time == ms("2024-06-17T08:20:00Z") && $0.at == LatLon(46.1210, -0.4250) })
    }

    func testOldArchives() throws {
        let (marks, _) = try read(#"""
            {"locations": [{"latitudeE7": 461178000, "longitudeE7": -4292000, "accuracy": 20, "activity": [{"activity": [{"type": "STILL"}]}], "timestamp": "2019-03-02T10:00:00.123Z"},
                {"timestampMs": "1400000000000", "latitudeE7": 461178000, "longitudeE7": -4292000, "velocity": 3}, {"broken": true}]}
            """#)
        XCTAssertEqual(marks.count, 2)
        XCTAssertEqual(marks[1].time, 1_400_000_000_000)
        XCTAssertEqual(marks[1].speed, 3)

        let (more, remarks) = try read(#"""
            {"timelineObjects": [
                {"placeVisit": {"location": {"latitudeE7": 461178000, "longitudeE7": -4292000, "name": "Café « Test »", "address": "1 Rue Test\n96100 Sainte-Lune"}, "duration": {"startTimestamp": "2021-05-01T12:00:00Z", "endTimestamp": "2021-05-01T13:30:00Z"}}},
                {"activitySegment": {"startLocation": {"latitudeE7": 461178000, "longitudeE7": -4292000}, "endLocation": {"latitudeE7": 461300000, "longitudeE7": -4100000}, "duration": {"startTimestamp": "2021-05-01T13:30:00Z", "endTimestamp": "2021-05-01T14:00:00Z"}, "activityType": "CYCLING",
                  "waypointPath": {"waypoints": [{"latE7": 461200000, "lngE7": -4200000}, {"latE7": 461250000, "lngE7": -4150000}]}}}]}
            """#)
        XCTAssertEqual(remarks[0].name, "Café « Test »")
        XCTAssertEqual(remarks[0].where, "1 Rue Test 96100 Sainte-Lune")
        XCTAssertEqual(remarks[1].travel, .Cycle)
        let spread = more.filter { $0.at == LatLon(46.12, -0.42) }
        XCTAssertEqual(spread.count, 1)
        XCTAssertEqual(spread.first?.time, ms("2021-05-01T13:40:00Z"))
    }

    func testGpxThereAndBack() throws {
        let marks = [Mark(ms("2026-12-17T07:00:00Z"), LatLon(46.1178, -0.4292), altitudeM: 12.5), Mark(ms("2026-12-17T07:00:10Z"), LatLon(46.1180, -0.4290))]
        let visit = Remark(ms("2026-12-17T05:00:00Z"), ms("2026-12-17T07:00:00Z"), at: LatLon(46.1178, -0.4292), name: "Chez <Zoé> & co")
        let ride = Remark(ms("2026-12-17T07:00:00Z"), ms("2026-12-17T07:30:00Z"), travel: .Transit)
        let out = OutputStream.toMemory()
        let gpx = try TimelineFile.GpxWriter(out)
        try gpx.remark(visit, visit.at!)
        try gpx.remark(ride, visit.at!)
        try gpx.track("2026-12-17", marks)
        try gpx.close()
        let (back, remarks) = try read(String(decoding: out.property(forKey: .dataWrittenToMemoryStreamKey) as! Data, as: UTF8.self))
        XCTAssertEqual(back, marks)
        XCTAssertEqual(remarks.map(\.name), ["Chez <Zoé> & co", nil])
        XCTAssertEqual(remarks.map(\.travel), [nil, .Transit])
        XCTAssertEqual(remarks[0].to, visit.to)
        // A recorded walk of another app.
        let (others, _) = try read(#"<?xml version="1.0"?><gpx version="1.1" creator="X"><trk><trkseg><trkpt lon="-0.35" lat="46.08"><ele>3</ele><time>2026-01-01T10:00:00+01:00</time></trkpt><trkpt lat="46.18" lon="-0.35"/></trkseg></trk></gpx>"#)
        XCTAssertEqual(others, [Mark(ms("2026-01-01T09:00:00Z"), LatLon(46.08, -0.35), altitudeM: 3)])
    }

    func testOtherFilesAreRefused() throws {
        XCTAssertThrowsError(try read("hello")) { XCTAssertTrue($0 is IllegalArgument) }
        XCTAssertThrowsError(try read("<html></html>")) { XCTAssertTrue($0 is IllegalArgument) }
        XCTAssertThrowsError(try read(#"{"semanticSegments": [{"startTime": "#)) { XCTAssertTrue($0 is IllegalArgument) }
        XCTAssertThrowsError(try read("<!DOCTYPE gpx [<!ENTITY a 'b'>]><gpx></gpx>")) { XCTAssertTrue($0 is IllegalArgument) }
        XCTAssertEqual(try read(#"{"anything": {"locations": [{"latitudeE7": 1, "longitudeE7": 1, "timestampMs": "5"}]}}"#).0.count, 0)
    }

    func testALargeFileIsReadInPieces() throws {
        var text = #"{"locations": ["#
        for i in 0..<60_000 {
            if i > 0 { text += "," }
            text += #"{"latitudeE7": \#(461178000 + i), "longitudeE7": -4292000, "timestampMs": "\#(1_500_000_000_000 + i * 60_000)", "source": "WIFI \" ] }"}"#
        }
        text += "]}"
        var batches = 0
        var count = 0
        try TimelineFile.read(InputStream(data: Data(text.utf8))) { batches += 1; count += $0.marks.count }
        XCTAssertEqual(count, 60_000)
        XCTAssertTrue(batches >= 14, "\(batches)")
    }
}

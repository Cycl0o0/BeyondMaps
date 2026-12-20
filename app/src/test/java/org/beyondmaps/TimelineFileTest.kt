package org.beyondmaps

import org.beyondmaps.core.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.StringReader
import java.io.StringWriter
import java.time.Instant

/** Histories brought from elsewhere. The shapes are those of Google's exports; the places are made up. */
class TimelineFileTest {
    private fun read(text: String): Pair<List<Mark>, List<Remark>> {
        val marks = ArrayList<Mark>()
        val remarks = ArrayList<Remark>()
        TimelineFile.read(StringReader(text)) { marks += it.marks; remarks += it.remarks }
        return marks to remarks
    }

    private fun ms(t: String) = Instant.parse(t).toEpochMilli()

    @Test
    fun androidExport() {
        val (marks, remarks) = read("""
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
        """)
        assertEquals(listOf(Travel.Transit), remarks.map { it.travel })
        assertEquals(ms("2024-06-17T07:30:00Z"), remarks.single().from)
        assertTrue(marks.any { it.time == ms("2024-06-17T07:31:00Z") && it.at == LatLon(46.1178, -0.4292) })
        val signal = marks.single { it.time == ms("2024-06-17T08:05:00Z") }
        assertEquals(13f, signal.accuracyM)
        assertEquals(60.5f, signal.altitudeM)
        // Read as a day: the visit, then the tram.
        val told = Journal.read(marks)
        assertTrue("$told", told.first().let { it is Stay && it.from == ms("2024-06-17T06:00:00Z") } && told.any { it is Move })
    }

    @Test
    fun iosExport() {
        val (marks, remarks) = read("""[
            {"endTime": "2024-06-17T10:15:00.000+02:00", "startTime": "2024-06-17T08:15:00.000+02:00", "visit": {"topCandidate": {"semanticType": "Work", "placeLocation": "geo:46.117800,-0.429200"}}},
            {"endTime": "2024-06-17T10:45:00.000+02:00", "startTime": "2024-06-17T10:15:00.000+02:00", "activity": {"start": "geo:46.1178,-0.4292", "end": "geo:46.1300,-0.4100", "topCandidate": {"type": "walking"}, "distanceMeters": "2000.0"}},
            {"endTime": "2024-06-17T12:00:00.000+02:00", "startTime": "2024-06-17T10:00:00.000+02:00", "timelinePath": [{"point": "geo:46.1210,-0.4250", "durationMinutesOffsetFromStartTime": "20"}]}
        ]""")
        assertEquals(listOf(Travel.Walk), remarks.map { it.travel })
        assertTrue(marks.any { it.time == ms("2024-06-17T08:20:00Z") && it.at == LatLon(46.1210, -0.4250) })
    }

    @Test
    fun oldArchives() {
        val (marks, _) = read("""{"locations": [{"latitudeE7": 461178000, "longitudeE7": -4292000, "accuracy": 20, "activity": [{"activity": [{"type": "STILL"}]}], "timestamp": "2019-03-02T10:00:00.123Z"},
            {"timestampMs": "1400000000000", "latitudeE7": 461178000, "longitudeE7": -4292000, "velocity": 3}, {"broken": true}]}""")
        assertEquals(2, marks.size)
        assertEquals(1_400_000_000_000, marks[1].time)
        assertEquals(3f, marks[1].speed)

        val (more, remarks) = read("""{"timelineObjects": [
            {"placeVisit": {"location": {"latitudeE7": 461178000, "longitudeE7": -4292000, "name": "Café « Test »", "address": "1 Rue Test\n96100 Sainte-Lune"}, "duration": {"startTimestamp": "2021-05-01T12:00:00Z", "endTimestamp": "2021-05-01T13:30:00Z"}}},
            {"activitySegment": {"startLocation": {"latitudeE7": 461178000, "longitudeE7": -4292000}, "endLocation": {"latitudeE7": 461300000, "longitudeE7": -4100000}, "duration": {"startTimestamp": "2021-05-01T13:30:00Z", "endTimestamp": "2021-05-01T14:00:00Z"}, "activityType": "CYCLING",
              "waypointPath": {"waypoints": [{"latE7": 461200000, "lngE7": -4200000}, {"latE7": 461250000, "lngE7": -4150000}]}}}]}""")
        assertEquals("Café « Test »", remarks[0].name)
        assertEquals("1 Rue Test 96100 Sainte-Lune", remarks[0].where)
        assertEquals(Travel.Cycle, remarks[1].travel)
        assertEquals(ms("2021-05-01T13:40:00Z"), more.single { it.at == LatLon(46.12, -0.42) }.time)
    }

    @Test
    fun gpxThereAndBack() {
        val marks = listOf(Mark(ms("2026-12-17T07:00:00Z"), LatLon(46.1178, -0.4292), altitudeM = 12.5f), Mark(ms("2026-12-17T07:00:10Z"), LatLon(46.1180, -0.4290)))
        val visit = Remark(ms("2026-12-17T05:00:00Z"), ms("2026-12-17T07:00:00Z"), LatLon(46.1178, -0.4292), "Chez <Zoé> & co")
        val ride = Remark(ms("2026-12-17T07:00:00Z"), ms("2026-12-17T07:30:00Z"), travel = Travel.Transit)
        val out = StringWriter()
        TimelineFile.GpxWriter(out).use { it.remark(visit, visit.at!!); it.remark(ride, visit.at); it.track("2026-12-17", marks) }
        val (back, remarks) = read(out.toString())
        assertEquals(marks, back)
        assertEquals(listOf("Chez <Zoé> & co", null), remarks.map { it.name })
        assertEquals(listOf(null, Travel.Transit), remarks.map { it.travel })
        assertEquals(visit.to, remarks[0].to)
        // A recorded walk of another app.
        val (others, _) = read("""<?xml version="1.0"?><gpx version="1.1" creator="X"><trk><trkseg><trkpt lon="-0.35" lat="46.08"><ele>3</ele><time>2026-01-01T10:00:00+01:00</time></trkpt><trkpt lat="46.18" lon="-0.35"/></trkseg></trk></gpx>""")
        assertEquals(listOf(Mark(ms("2026-01-01T09:00:00Z"), LatLon(46.08, -0.35), altitudeM = 3f)), others)
    }

    @Test
    fun otherFilesAreRefused() {
        assertThrows(IllegalArgumentException::class.java) { read("hello") }
        assertThrows(IllegalArgumentException::class.java) { read("<html></html>") }
        assertThrows(IllegalArgumentException::class.java) { read("""{"semanticSegments": [{"startTime": """) }
        assertThrows(IllegalArgumentException::class.java) { read("<!DOCTYPE gpx [<!ENTITY a 'b'>]><gpx></gpx>") }
        assertEquals(0, read("""{"anything": {"locations": [{"latitudeE7": 1, "longitudeE7": 1, "timestampMs": "5"}]}}""").first.size)
    }

    @Test
    fun aLargeFileIsReadInPieces() {
        val text = buildString {
            append("""{"locations": [""")
            repeat(60_000) { i -> if (i > 0) append(','); append("""{"latitudeE7": ${461178000 + i}, "longitudeE7": -4292000, "timestampMs": "${1_500_000_000_000 + i * 60_000L}", "source": "WIFI \" ] }"}""") }
            append("]}")
        }
        var batches = 0
        var count = 0
        TimelineFile.read(StringReader(text)) { batches++; count += it.marks.size }
        assertEquals(60_000, count)
        assertTrue("$batches", batches >= 14)
    }
}

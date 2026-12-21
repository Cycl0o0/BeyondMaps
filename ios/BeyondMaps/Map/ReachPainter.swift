import UIKit

/// Paints how far one gets as one picture, the nearer bands over the farther ones. By public transport it is what one
/// walks around each stop with the time left: thousands of discs, which drawn one by one would darken one another.
enum ReachPainter {
    private static let WALK = 1.25
    private static let MAX_WALK_M = 900.0
    private static let SIZE = 1_600

    /// The streets have to be read through it.
    static let OPACITY = 0.66
    private static let OTHER_NIGHT: RGB = 0x26293A

    /// The colors of the bands as they come out on the map, for its legend: over the ground, and at night in the light of
    /// Mapbox Standard, which dims them a little.
    static func shown(_ shades: Shades, _ standard: Bool) -> [RGB] {
        // The other maps have a night of their own, darker and bluer.
        let ground = shades.dark && !standard ? OTHER_NIGHT : shades.map.land
        let light = shades.dark && standard ? 0.84 : 1.0
        return shades.map.reach.map { c in
            stride(from: 16, through: 0, by: -8).reduce(RGB(0)) { out, at in
                let mixed = (Double((c >> RGB(at)) & 0xFF) * OPACITY + Double((ground >> RGB(at)) & 0xFF) * (1 - OPACITY)) * light
                return out << 8 | RGB(mixed)
            }
        }
    }

    static func paint(_ r: Reach, _ shades: Shades) -> (UIImage, Bounds) {
        // Trains go far: what is beyond a region is left to the list.
        let near = r.stops.filter { Geodesy.quick($0.at, r.from) < 60_000 }
        let margin = r.areas.isEmpty ? MAX_WALK_M * 1.1 : 50.0
        let all = Bounds.of(near.map(\.at) + r.areas.flatMap { $0.flatMap { $0 } } + [r.from])!
        let corner = Geodesy.boundsAround(LatLon(all.south, all.west), margin)
        let other = Geodesy.boundsAround(LatLon(all.north, all.east), margin)
        let (west, north) = Mercator.world(LatLon(other.north, corner.west))
        let (east, south) = Mercator.world(LatLon(corner.south, other.east))
        // Square, as the world is in this projection: a circle stays one.
        let side = max(east - west, south - north)
        let scale = Double(SIZE) / side
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = false
        let picture = UIGraphicsImageRenderer(size: CGSize(width: SIZE, height: SIZE), format: format).image { context in
            let c = context.cgContext
            func spot(_ p: (Double, Double)) -> CGPoint { CGPoint(x: (p.0 - west) * scale, y: (p.1 - north) * scale) }
            for band in r.bands.indices.reversed() {
                c.setFillColor(UIColor(shades.map.reach[band]).cgColor)
                if let rings = r.areas[safe: band] {
                    // Holes are rings too: what is inside an odd number of them is reached.
                    let path = CGMutablePath()
                    for ring in rings {
                        for (i, at) in ring.enumerated() {
                            if i == 0 { path.move(to: spot(Mercator.world(at))) } else { path.addLine(to: spot(Mercator.world(at))) }
                        }
                        path.closeSubpath()
                    }
                    c.addPath(path)
                    c.fillPath(using: .evenOdd)
                    continue
                }
                if !r.areas.isEmpty { continue }
                func disc(_ at: LatLon, _ seconds: Double) {
                    if seconds <= 0 { return }
                    let meters = min(seconds * WALK, MAX_WALK_M)
                    let pixels = max(meters / (Mercator.metersPerPixel(at.lat, 0) * Mercator.TILE_PX) * scale, 1.5)
                    let center = spot(Mercator.world(at))
                    c.fillEllipse(in: CGRect(x: center.x - pixels, y: center.y - pixels, width: 2 * pixels, height: 2 * pixels))
                }
                let limit = Double(r.bands[band]) * 60
                for s in near { disc(s.at, limit - Double(s.minutes) * 60) }
                disc(r.from, limit)
            }
        }
        let top = Mercator.point(west, north)
        let bottom = Mercator.point(west + side, north + side)
        return (picture, Bounds(bottom.lat, top.lon, top.lat, bottom.lon))
    }
}

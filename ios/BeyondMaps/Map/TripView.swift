import Foundation

/// The ends of a route and the stops on it; true for the ends.
extension Route {
    func ends() -> [Pair<LatLon, Bool>] {
        let rides = legs.filter { !$0.isWalk }
        let stops = rides.flatMap { [$0.from.position, $0.to.position] } + steps.filter { $0.maneuver.type == "arrive" && $0.maneuver.modifier == "stop" }.map(\.at)
        return stops.map { Pair($0, false) } + [Pair(geometry[0], true), Pair(geometry[geometry.count - 1], true)]
    }
}

extension MapController {
    /// Draws a trip under way. `begins`: it was not shown yet.
    func draw(_ g: Guidance, _ fix: Fix?, _ begins: Bool) {
        let p = g.progress
        position(p.offRoute ? fix?.position ?? p.snapped : p.snapped, p.offRoute ? fix?.course : p.bearing, 0.0, 950)
        if begins {
            guide(true)
            setPins([])
            let all = g.route.ends()
            setEnds(all.indices.filter { $0 != all.count - 2 }.map { all[$0] })
            follow(.Guidance)
        }
        setRoutes([g.route], 0, traveledM: p.alongM)
        let turns = g.phase == .OnRoute && g.route.legs.isEmpty && g.next.map { $0.maneuver.type != "arrive" } == true
        setTurn(turns ? g.route.geometry : nil, p.alongM + p.toNextM)
        let fast = (g.speed ?? 0) > 22
        guidanceZoom(
            g.route.mode == .Walk ? 17.6
                : g.route.mode == .Cycle ? 17.0
                : p.toNextM < 180 ? 17.3
                : fast && p.toNextM > 1_500 ? 14.8
                : p.toNextM > 900 ? 15.6
                : 16.5
        )
    }
}

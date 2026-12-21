import MapboxMaps
import SwiftUI

/// The map under everything. Mapbox's SDK refuses to make a map without a token: the ground stays bare, and the card says why.
struct MapSurface: View {
    let map: MapController
    let starts: Bool
    let start: CameraOptions
    @Environment(\.tints) private var t

    var body: some View {
        if starts {
            Surface(map: map, start: start).ignoresSafeArea()
        } else {
            Color(t.shades.map.land).ignoresSafeArea()
        }
    }
}

private struct Surface: UIViewRepresentable {
    let map: MapController
    let start: CameraOptions

    func makeCoordinator() -> MapController { map }

    func makeUIView(context: Context) -> MapboxMaps.MapView {
        let view = MapboxMaps.MapView(frame: .zero, mapInitOptions: MapInitOptions(cameraOptions: start, styleURI: nil))
        map.attach(view, start)
        return view
    }

    func updateUIView(_ view: MapboxMaps.MapView, context: Context) {}

    static func dismantleUIView(_ view: MapboxMaps.MapView, coordinator: MapController) { coordinator.detach(view) }
}

import Foundation

extension AppModel {
    /// Adds the places of a file to the saved ones: those already kept are not kept twice.
    func importPlaces(_ url: URL) {
        let open = url.startAccessingSecurityScopedResource()
        defer { if open { url.stopAccessingSecurityScopedResource() } }
        guard let data = try? Data(contentsOf: url), let points = try? Exchange.read(String(decoding: data, as: UTF8.self)) else {
            message = string(.import_failed)
            return
        }
        let added = graph.saved.import(points)
        message = plural(.imported, added, added)
    }

    /// The saved places in a file named `name`, written as its end says, for the person to put where they want.
    func exportPlaces(_ name: String) -> URL? {
        let points = graph.saved.export()
        let text = name.hasSuffix("gpx") ? Exchange.writeGpx(points) : name.hasSuffix("geojson") ? Exchange.writeGeoJson(points) : Exchange.writeJson(points)
        let file = FileManager.default.temporaryDirectory.appendingPathComponent(name)
        do {
            try text.write(to: file, atomically: true, encoding: .utf8)
            return file
        } catch {
            message = string(.export_failed)
            return nil
        }
    }
}

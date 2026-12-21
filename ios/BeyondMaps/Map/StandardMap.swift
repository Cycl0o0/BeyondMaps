import Foundation

/// Mapbox Standard in the colors of the theme, for the map and for the pictures of it.
enum StandardMap {
    static let STANDARD = "mapbox://styles/mapbox/standard"
    static let STANDARD_SATELLITE = "mapbox://styles/mapbox/standard-satellite"

    /// The settings of Mapbox Standard for a scene.
    static func settings(_ s: Scene) -> [(String, Any)] {
        var all: [(String, Any)] = []
        all.append(("lightPreset", s.dark ? "night" : "day"))
        all.append(("show3dObjects", s.buildings))
        all.append(("showTransitLabels", true))
        all.append(("showPedestrianRoads", s.view != .Drive))
        // Its plans inside buildings, where it has some: airports, some stations.
        all.append(("showIndoor", s.view != .Drive))
        // Quiet on the way somewhere, talkative when looking around.
        all.append(("densityPointOfInterestLabels", s.view == .Drive ? 1.0 : s.view == .Transit ? 2.0 : 4.0))
        if s.view != .Satellite {
            let look = s.shades.map
            all.append(("colorMotorways", hex(look.motorways)))
            all.append(("colorTrunks", hex(look.trunks)))
            // The light of NIGHT leaves about half of the night's colors.
            all.append(("colorLand", hex(look.land)))
            all.append(("colorWater", hex(look.water)))
            all.append(("colorRoads", hex(look.roads)))
            if let night = look.night {
                all.append(("colorGreenspace", night.greenspace))
                all.append(("colorCommercial", night.commercial))
                all.append(("colorEducation", night.education))
                all.append(("colorMedical", night.medical))
                all.append(("colorIndustrial", night.industrial))
                all.append(("colorBuildings", s.buildings ? night.buildings : night.flat))
            }
            all.append(("colorPlaceLabelSelect", hex(look.chosen)))
            all.append(("colorBuildingSelect", hex(look.chosenBuilding)))
        }
        return all
    }

    /// The whole style, already set for the scene: loaded plain, it would flash its day colors at night.
    static func json(_ s: Scene) -> String {
        let config = settings(s).map { k, v in "\"\(k)\":" + (v is String ? "\"\(v)\"" : "\(v)") }.joined(separator: ",")
        let satellite = s.view == .Satellite
        let url = satellite ? STANDARD_SATELLITE : STANDARD
        let night = s.shades.map.night.flatMap { satellite ? nil : self.night($0) } ?? ""
        return #"{"version":8,\#(night)"imports":[{"id":"basemap","url":"\#(url)","config":{\#(config)}}],"glyphs":"mapbox://fonts/mapbox/{fontstack}/{range}.pbf","sources":{},"layers":[]}"#
    }

    /// The light and the far haze of the night. Those of Standard are navy blue, and turn any ground to it: waters and land look the same.
    private static func night(_ n: Night) -> String {
        #""lights":[{"id":"ambient","type":"ambient","properties":{"color":"\#(n.ambient)","intensity":0.5}},"#
            + #"{"id":"directional","type":"directional","properties":{"color":"\#(n.sun)","direction":[270,20],"intensity":["interpolate",["linear"],["zoom"],13,0,14,0.5],"cast-shadows":true,"shadow-intensity":0.5}}],"#
            + #""fog":{"range":["interpolate",["linear"],["zoom"],13,["literal",[1,10]],15,["literal",[1,4]],22,["literal",[14,20]]],"vertical-range":[30,120],"#
            + #""color":"\#(n.fog)","high-color":"\#(n.haze)","space-color":"\#(n.space)","horizon-blend":0.02,"star-intensity":0.15},"#
    }
}

import type { StyleSpecification } from "mapbox-gl/esm";
import type { Night, Shades } from "./palette.ts";

/** What the map is for at the moment. */
export type MapView = "Explore" | "Drive" | "Transit" | "Satellite";

/** How Mapbox Standard is drawn: what it is for, and the colors of the theme at this hour. */
export interface StandardLook {
	view: MapView;
	dark: boolean;
	buildings: boolean;
	shades: Shades;
}

/** Mapbox Standard in the colors of the theme (map/StandardMap.kt): its settings for a look. */
export function standardSettings(s: StandardLook): Record<string, string | number | boolean> {
	const m = s.shades.map;
	return {
		lightPreset: s.dark ? "night" : "day",
		show3dObjects: s.buildings,
		showTransitLabels: true,
		showPedestrianRoads: s.view !== "Drive",
		// Its plans inside buildings, where it has some: airports, some stations.
		showIndoor: s.view !== "Drive",
		// Quiet on the way somewhere, talkative when looking around.
		densityPointOfInterestLabels: s.view === "Drive" ? 1 : s.view === "Transit" ? 2 : 4,
		...(s.view === "Satellite"
			? {}
			: {
					colorMotorways: m.motorways,
					colorTrunks: m.trunks,
					colorLand: m.land,
					colorWater: m.water,
					colorRoads: m.roads,
					...(m.night
						? {
								colorGreenspace: m.night.greenspace,
								colorCommercial: m.night.commercial,
								colorEducation: m.night.education,
								colorMedical: m.night.medical,
								colorIndustrial: m.night.industrial,
								// Drawn flat, buildings lose hue, saturation and lightness at night: they are given more of each.
								colorBuildings: s.buildings ? m.night.buildings : m.night.flat,
							}
						: {}),
					colorPlaceLabelSelect: m.chosen,
					colorBuildingSelect: m.chosenBuilding,
				}),
	};
}

/** The light and the far haze of the night. Those of Standard are navy blue, and turn any ground to it: waters and land look the same. */
function nightOf(night: Night): Partial<StyleSpecification> {
	return {
		lights: [
			{ id: "ambient", type: "ambient", properties: { color: night.ambient, intensity: 0.5 } },
			{
				id: "directional",
				type: "directional",
				properties: { color: night.sun, direction: [270, 20], intensity: ["interpolate", ["linear"], ["zoom"], 13, 0, 14, 0.5], "cast-shadows": true, "shadow-intensity": 0.5 },
			},
		],
		fog: {
			range: ["interpolate", ["linear"], ["zoom"], 13, ["literal", [1, 10]], 15, ["literal", [1, 4]], 22, ["literal", [14, 20]]],
			"vertical-range": [30, 120],
			color: night.fog,
			"high-color": night.haze,
			"space-color": night.space,
			"horizon-blend": 0.02,
			"star-intensity": 0.15,
		},
	};
}

/** The whole style, already set for the look: loaded plain, it would flash its day colors at night. */
export function standardStyle(s: StandardLook): StyleSpecification {
	const satellite = s.view === "Satellite";
	const night = s.shades.map.night;
	return {
		version: 8,
		...(night && !satellite ? nightOf(night) : {}),
		imports: [{ id: "basemap", url: satellite ? "mapbox://styles/mapbox/standard-satellite" : "mapbox://styles/mapbox/standard", config: standardSettings(s) }],
		glyphs: "mapbox://fonts/mapbox/{fontstack}/{range}.pbf",
		sources: {},
		layers: [],
	};
}

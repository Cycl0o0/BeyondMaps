/**
 * What is asked of OpenStreetMap for the plans inside the buildings of an area (`south,west,north,east`). The servers
 * that answer it are volunteers': the app names the area, the site writes this question about it, and no other.
 */
export const indoorQuery = (box: string): string =>
	`[out:json][timeout:20];(way["indoor"~"^(room|corridor|area|level|wall)$"](${box});relation["indoor"~"^(room|corridor|area)$"](${box});node["indoor"="door"](${box});node["door"]["level"](${box});nwr["level"]["name"]["indoor"!~"."](${box}););out geom tags;`;

const BOX = /^-?\d{1,2}\.\d{5},-?\d{1,3}\.\d{5},-?\d{1,2}\.\d{5},-?\d{1,3}\.\d{5}$/;
/** In degrees: some streets around what a screen shows of a town, tilted or not. */
const WIDEST = 0.3;

/** Whether [box] is an area a person looks at, as the app writes one. */
export function isIndoorArea(box: string): boolean {
	if (!BOX.test(box)) {
		return false;
	}
	const [south, west, north, east] = box.split(",").map(Number) as [number, number, number, number];
	return north > south && east > west && north - south <= WIDEST && east - west <= WIDEST;
}

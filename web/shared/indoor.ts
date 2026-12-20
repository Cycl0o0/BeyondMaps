/**
 * What is asked of OpenStreetMap for the plans inside the buildings of an area (`south,west,north,east`). The servers
 * that answer it are volunteers': the app asks them this question, and the site passes on no other.
 */
export const indoorQuery = (box: string): string =>
	`[out:json][timeout:20];(way["indoor"~"^(room|corridor|area|level|wall)$"](${box});relation["indoor"~"^(room|corridor|area)$"](${box});node["indoor"="door"](${box});node["door"]["level"](${box});nwr["level"]["name"]["indoor"!~"."](${box}););out geom tags;`;

const BOX = /\((-?\d{1,2}\.\d{5},-?\d{1,3}\.\d{5},-?\d{1,2}\.\d{5},-?\d{1,3}\.\d{5})\)/;
/** In degrees: some streets around what a screen shows of a town, tilted or not. */
const WIDEST = 0.3;

/** Whether [data] is that question, about an area a person looks at. */
export function isIndoorQuery(data: string): boolean {
	const box = BOX.exec(data)?.[1];
	if (box === undefined || data !== indoorQuery(box)) {
		return false;
	}
	const [south, west, north, east] = box.split(",").map(Number) as [number, number, number, number];
	return north > south && east > west && north - south <= WIDEST && east - west <= WIDEST;
}

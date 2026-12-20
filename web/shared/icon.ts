import type { Palette } from "./palette.ts";

/** The pin of the app's icon and its dot, in a square of 108 of which the disc takes the middle 72. */
const PIN = "M54,80C61,70 71.5,60.5 71.5,48.5A17.5,17.5 0,1 0,36.5 48.5C36.5,60.5 47,70 54,80z";
const DOT = "M54,41.5a7,7 0,1 0,0.01 0z";

/**
 * The icon of a site in a theme: the pin of the phone's icon, on a disc of the accent, or on the flag as it is flown.
 * Its colors are attributes: the policy of the pages lets no style be written in a file.
 */
export function iconOf(palette: Palette): string {
	const { flag, ring, accent, signal } = palette;
	const stripes = flag.length > 0 ? flag : [accent];
	const height = 72 / stripes.length;
	// Each one down to the bottom, the next over it: no ground shows between two of them.
	const ground = stripes.map((color, i) => `<rect x="18" y="${(18 + i * height).toFixed(2)}" width="72" height="${(72 - i * height).toFixed(2)}" fill="${color}"/>`).join("");
	const circle = ring ? `<circle cx="54" cy="54" r="${(0.27 * 72).toFixed(2)}" fill="none" stroke="${ring}" stroke-width="${(0.1 * 72).toFixed(2)}"/>` : "";
	return `<svg xmlns="http://www.w3.org/2000/svg" viewBox="18 18 72 72"><clipPath id="disc"><circle cx="54" cy="54" r="36"/></clipPath><g clip-path="url(#disc)">${ground}${circle}</g><path d="${PIN}" fill="${palette.light.text}" stroke="${palette.light.card}" stroke-width="4" stroke-linejoin="round"/><path d="${DOT}" fill="${signal}"/></svg>\n`;
}

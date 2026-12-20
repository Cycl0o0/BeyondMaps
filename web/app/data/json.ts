import { at, type LatLon } from "../core/latlon.ts";
import { clean } from "../core/text.ts";

/** An answer of a service, of whatever shape it is: read with what follows, never trusted to have a field. */
// biome-ignore lint: the shape is what is being found out
export type Json = any;

export const list = (v: Json): Json[] => (Array.isArray(v) ? v : []);

/** A text, cleaned for display; numbers are read as text too. */
export const str = (v: Json): string | null => clean(typeof v === "number" || typeof v === "boolean" ? String(v) : v);

export function num(v: Json): number | null {
	const n = typeof v === "number" ? v : typeof v === "string" && v.trim() !== "" ? Number(v) : Number.NaN;
	return Number.isFinite(n) ? n : null;
}

export const int = (v: Json): number | null => {
	const n = num(v);
	return n === null ? null : Math.trunc(n);
};

export const bool = (v: Json): boolean => v === true || v === "true";

/** A `[longitude, latitude]` pair. */
export const pair = (v: Json): LatLon | null => at(num(v?.[1]), num(v?.[0]));

/** A time with its offset, in epoch milliseconds. */
export function instant(v: Json): number | null {
	const text = str(v);
	if (!text || !/T.*(Z|[+-]\d{2}:?\d{2})$/.test(text)) return null;
	const t = Date.parse(text);
	return Number.isFinite(t) ? t : null;
}

/** The values that are there. */
export const some = <T>(values: (T | null | undefined)[]): T[] => values.filter((v): v is T => v !== null && v !== undefined);

export const total = (values: number[]): number => values.reduce((a, b) => a + b, 0);

import { createSignal } from "solid-js";

/**
 * An object whose fields are followed one by one: what reads a field on the screen is written again when that field is
 * set. What is in a field is taken as it is, and replaced whole.
 */
export function observed<T extends object>(fields: T): T {
	const out = {} as T;
	for (const key of Object.keys(fields) as (keyof T & string)[]) {
		const [get, set] = createSignal(fields[key], { equals: Object.is, name: key });
		Object.defineProperty(out, key, { enumerable: true, get, set: (value: T[typeof key]) => void set(() => value) });
	}
	return out;
}

/** Something asked for over the network. */
export type Load<T> = { state: "busy" } | { state: "ready"; value: T } | { state: "failed"; failure: import("../data/http.ts").Failure };

export const BUSY: { state: "busy" } = { state: "busy" };
export const ready = <T>(value: T): Load<T> => ({ state: "ready", value });
export const failed = (failure: import("../data/http.ts").Failure): Load<never> => ({ state: "failed", failure });
export const valueOf = <T>(load: Load<T> | null | undefined): T | null => (load?.state === "ready" ? load.value : null);
/** An answer as what is shown of it. */
export const loaded = <T>(r: import("../data/http.ts").Result<T>): Load<T> => (r.ok ? ready(r.value) : failed(r.failure));

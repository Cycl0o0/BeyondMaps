import { indoorQuery } from "../../shared/indoor.ts";
import { type Bounds, inside } from "../core/latlon.ts";
import { type IndoorPlan, parseIndoor } from "../core/indoor.ts";
import { json, pace, ServiceError } from "./http.ts";

/** Overpass's public servers, the main one first (IndoorPlans.SERVERS): the next one when one is full or broken. */
const SERVERS = ["main", "mailru", "kumi", "coffee"] as const;
const REST_MS = 60_000;

/**
 * The plans inside buildings, from OpenStreetMap through Overpass (IndoorPlans.kt): asked only up close, once for an area
 * while the page is open, and left alone a while when all its servers fail.
 */
export class IndoorPlans {
	private known: { bounds: Bounds; plan: IndoorPlan } | null = null;
	private failedAt = 0;
	/** The server that answered last, asked first next time: one at capacity is not waited for at each building. */
	private good = 0;
	private readonly wait = pace(2_000);

	async within(area: Bounds, signal?: AbortSignal): Promise<IndoorPlan> {
		const k = this.known;
		if (k && inside(k.bounds, { lat: area.south, lon: area.west }) && inside(k.bounds, { lat: area.north, lon: area.east })) return k.plan;
		if (Date.now() - this.failedAt < REST_MS) throw new ServiceError("ServerError", "OpenStreetMap", "resting");
		const dy = (area.north - area.south) * 0.5;
		const dx = (area.east - area.west) * 0.5;
		const wide = { south: area.south - dy, west: area.west - dx, north: area.north + dy, east: area.east + dx };
		const box = [wide.south, wide.west, wide.north, wide.east].map((v) => v.toFixed(5)).join(",");
		const data = indoorQuery(box);
		let last: unknown = null;
		for (let i = 0; i < SERVERS.length; i++) {
			const n = (this.good + i) % SERVERS.length;
			await this.wait();
			try {
				const answer = await json("OpenStreetMap", "overpass", SERVERS[n]!, { query: { data }, ...(signal ? { signal } : {}) });
				this.good = n;
				const plan = parseIndoor(answer);
				this.known = { bounds: wide, plan };
				return plan;
			} catch (error) {
				if (signal?.aborted) throw error;
				last = error;
			}
		}
		this.failedAt = Date.now();
		throw last instanceof ServiceError ? last : new ServiceError("ServerError", "OpenStreetMap");
	}
}

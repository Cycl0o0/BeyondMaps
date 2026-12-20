import { site } from "../shared/site.ts";
import { fail } from "./http.ts";
import type { Verdict } from "./quota.ts";
import { addressOf, isOwnPage } from "./session.ts";

/**
 * The visitors of a public site (`public` in site.json): anyone, in a browser or with the app on a phone. They are not
 * known, so they are told apart by where they ask from, and held to what a person asks: so much in a minute, which
 * Cloudflare counts close to them before anything else is done, and so much of each service in a day, which the counter
 * keeps (quota.ts).
 */

/**
 * Where a visitor asks from, when they may ask at all: a page of another site may not, which would spend here what its
 * own readers ask for. Null for such a page.
 */
export function visitorOf(request: Request): string | null {
	return isOwnPage(request, true) ? addressOf(request) : null;
}

/** Whether a visitor asks faster than a person does: tiles and pictures by the dozen, the rest one by one. */
export async function tooFast(env: Env, visitor: string, tile = false): Promise<boolean> {
	const { success } = await (tile ? env.BULK : env.ASKS).limit({ key: visitor });
	return !success;
}

const DAY_MS = 24 * 60 * 60 * 1000;

/**
 * What a visitor is answered when they may not have what they ask for, and when to come back: in a minute for one who
 * asks too fast, when the day turns (UTC) for one whose part of the day is taken or who comes after the site had its
 * own. What the site may take of a month, or for good, has no such time.
 */
export function refused(why: Exclude<Verdict, "ok"> | "too_many_requests"): Response {
	if (why === "over_allowance") {
		return fail(429, "over_allowance");
	}
	if (why === "over_day") {
		return fail(429, "over_day", { "Retry-After": String(Math.ceil((DAY_MS - (Date.now() % DAY_MS)) / 1000)) });
	}
	return fail(429, "too_many_requests", { "Retry-After": "60" });
}

/** Whether a door is shut on this site whatever its key: a public one takes nothing of what it was given no part of (`caps`). */
export const shut = (cap: number | null): boolean => site.public && cap === 0;

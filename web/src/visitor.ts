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

/** What a visitor is answered when they may not have what they ask for; one who took their part of the day is told when to come back. */
export function refused(verdict: Exclude<Verdict, "ok">): Response {
	if (verdict === "over_allowance") {
		return fail(429, "over_allowance");
	}
	return fail(429, "too_many_requests", { "Retry-After": "60" });
}

/** Whether a door is shut on this site whatever its key: a public one takes nothing of what it was given no part of (`caps`). */
export const shut = (cap: number | null): boolean => site.public && cap === 0;

import { DurableObject } from "cloudflare:workers";
import { capFor, dayFor, type Product, PRODUCTS, takenBefore } from "../shared/products.ts";
import { site } from "../shared/site.ts";
import { randomBase64Url, toBase64Url } from "./util.ts";

export { type Product, PRODUCTS };

/**
 * What the site may take of each service. The phone uses the same keys and counts apart: the web stops at its share of
 * each monthly allowance (`share` in site.json). What is given once it counts as the phone does, by itself and up to the
 * same end. A site may set a number of its own for a product (`caps`), which is then all that counts for it.
 */

const entry = (product: Product): { free: number | null; once?: true } => PRODUCTS[product];

/** What was taken of a product outside of this counter. */
const before = (product: Product): number => takenBefore(site, product);

/** What the site's use of a product is read against; null when nothing holds it back. */
export const capOf = (product: Product): number | null => capFor(site, product);

/** Where the site stops asking: at its share of the month; of what is given once, shortly before its end, as the phone does (`Quota.allows`). */
function end(product: Product): number | null {
	const p = entry(product);
	const cap = capOf(product);
	return p.once && p.free !== null && cap !== null ? Math.min(cap, Math.floor((p.free * 95) / 100)) : cap;
}

/** A visitor of a public site may take in a day this part of what the site may take in a month. */
const PART = 20;
/** And this part of what it may take in a day, of a service that counts by the day. */
const DAY_PART = 10;
/** And of nothing more than this, however much the site may take. */
const MOST_A_DAY = 1_500;
/** Nor less than this, of what the site has any of. */
const LEAST_A_DAY = 10;

/** What one visitor may take of a product in a day; null when nothing holds the site itself back. */
export function partOf(product: Product): number | null {
	const stop = end(product);
	if (stop === null) {
		return null;
	}
	const left = stop - before(product);
	if (left <= 0) {
		return 0;
	}
	const part = Math.min(MOST_A_DAY, Math.max(LEAST_A_DAY, Math.ceil(left / PART)));
	const day = dayFor(site, product);
	return day === null ? part : Math.min(part, Math.max(LEAST_A_DAY, Math.ceil(day / DAY_PART)));
}

function period(product: Product, now: Date): string {
	return entry(product).once ? "once" : now.toISOString().slice(0, 7);
}

const dayOf = (now: Date): string => now.toISOString().slice(0, 10);

/** What a visitor is told when they may not have what they ask for. */
export type Verdict = "ok" | /** The site has taken its share. */ "over_allowance" | /** This visitor has taken theirs for the day. */ "too_many_requests";

/** Counts the requests of the month, and refuses those that would go past what the web may ask for. A single object (`getByName("counter")`). */
export class Counter extends DurableObject<Env> {
	constructor(ctx: DurableObjectState, env: Env) {
		super(ctx, env);
		const sql = ctx.storage.sql;
		sql.exec("CREATE TABLE IF NOT EXISTS counts (product TEXT NOT NULL, period TEXT NOT NULL, n INTEGER NOT NULL, PRIMARY KEY (product, period))");
		// What each visitor of a public site took today, under a number that says nothing of them past the day.
		sql.exec("CREATE TABLE IF NOT EXISTS visits (day TEXT NOT NULL, who TEXT NOT NULL, product TEXT NOT NULL, n INTEGER NOT NULL, PRIMARY KEY (day, who, product))");
		sql.exec("CREATE TABLE IF NOT EXISTS kept (name TEXT NOT NULL PRIMARY KEY, value TEXT NOT NULL)");
	}

	/** Counts [n] requests about to be sent; false when they would go past what the web may ask for. */
	spend(product: Product, n: number): boolean {
		const when = period(product, new Date());
		if (!this.#fits(product, when, n)) {
			return false;
		}
		this.#add(product, when, n);
		return true;
	}

	/**
	 * The same for a visitor of a public site, who is at [address]: counted against what the site may take, and against
	 * what one visitor may take in a day, so that no one empties the month alone.
	 */
	async spendFor(address: string, product: Product, n: number): Promise<Verdict> {
		const now = new Date();
		const day = dayOf(now);
		const who = await this.#visitor(address, day);
		const when = period(product, now);
		const most = dayFor(site, product);
		// A service that stops a key for the day stops it for everyone who shares it: the site keeps to its share of that day too.
		if (!this.#fits(product, when, n) || (most !== null && this.#today(day, product) + n > most)) {
			return "over_allowance";
		}
		const part = partOf(product);
		if (part !== null && this.#visit(day, who, product) + n > part) {
			return "too_many_requests";
		}
		this.#add(product, when, n);
		this.ctx.storage.sql.exec("INSERT INTO visits (day, who, product, n) VALUES (?, ?, ?, ?) ON CONFLICT (day, who, product) DO UPDATE SET n = n + excluded.n", day, who, product, n);
		return "ok";
	}

	/**
	 * Gives back what was counted before it was asked for, and did not come: [n] to the site and, on a public one, [m]
	 * to the visitor at [address], whose day may be held to more than what came.
	 */
	async refund(product: Product, n: number, address: string | null = null, m = n): Promise<void> {
		if (n <= 0) {
			return;
		}
		const now = new Date();
		const when = period(product, now);
		this.#add(product, when, -Math.min(n, this.#count(product, when)));
		if (address !== null && m > 0) {
			const day = dayOf(now);
			const who = await this.#visitor(address, day);
			this.ctx.storage.sql.exec("UPDATE visits SET n = MAX(0, n - ?) WHERE day = ? AND who = ? AND product = ?", Math.min(n, m), day, who, product);
		}
	}

	/** Counts what came beyond what was asked for: it was given, and nothing can refuse it any more. */
	async owed(product: Product, n: number, address: string | null = null): Promise<void> {
		if (n <= 0) {
			return;
		}
		const now = new Date();
		this.#add(product, period(product, now), n);
		if (address !== null) {
			const day = dayOf(now);
			this.ctx.storage.sql.exec("INSERT INTO visits (day, who, product, n) VALUES (?, ?, ?, ?) ON CONFLICT (day, who, product) DO UPDATE SET n = n + excluded.n", day, await this.#visitor(address, day), product, n);
		}
	}

	/** The day after, what was counted of each visitor goes with the secret their numbers were made from, whether or not anyone comes. */
	override alarm(): void {
		this.#forget(dayOf(new Date()));
	}

	/** What was taken of each product: by the web and, of what is given once, before it. */
	used(): Partial<Record<Product, number>> {
		const now = new Date();
		const out: Partial<Record<Product, number>> = {};
		for (const product of Object.keys(PRODUCTS) as Product[]) {
			const n = before(product) + this.#count(product, period(product, now));
			if (n > 0) {
				out[product] = n;
			}
		}
		return out;
	}

	/**
	 * A secret of this site alone, made the first time it is asked for and never shown: what a public site seals the
	 * addresses of photos with, having no password to make one from (photo.ts).
	 */
	secret(): string {
		return this.#kept("secret") ?? this.#keep("secret", randomBase64Url(32));
	}

	#fits(product: Product, when: string, n: number): boolean {
		const stop = end(product);
		return stop === null || before(product) + this.#count(product, when) + n <= stop;
	}

	#count(product: Product, when: string): number {
		return this.ctx.storage.sql.exec<{ n: number }>("SELECT n FROM counts WHERE product = ? AND period = ?", product, when).toArray()[0]?.n ?? 0;
	}

	#add(product: Product, when: string, n: number): void {
		this.ctx.storage.sql.exec("INSERT INTO counts (product, period, n) VALUES (?, ?, ?) ON CONFLICT (product, period) DO UPDATE SET n = n + excluded.n", product, when, n);
	}

	#visit(day: string, who: string, product: Product): number {
		return this.ctx.storage.sql.exec<{ n: number }>("SELECT n FROM visits WHERE day = ? AND who = ? AND product = ?", day, who, product).toArray()[0]?.n ?? 0;
	}

	/** What all the visitors took of a product in a day. */
	#today(day: string, product: Product): number {
		return this.ctx.storage.sql.exec<{ n: number | null }>("SELECT SUM(n) AS n FROM visits WHERE day = ? AND product = ?", day, product).toArray()[0]?.n ?? 0;
	}

	/** Forgets every day but [day]: what each visitor took, and the secrets of those days. */
	#forget(day: string): void {
		const sql = this.ctx.storage.sql;
		sql.exec("DELETE FROM visits WHERE day <> ?", day);
		sql.exec("DELETE FROM kept WHERE name LIKE 'day/%' AND name <> ?", `day/${day}`);
	}

	#kept(name: string): string | null {
		return this.ctx.storage.sql.exec<{ value: string }>("SELECT value FROM kept WHERE name = ?", name).toArray()[0]?.value ?? null;
	}

	#keep(name: string, value: string): string {
		this.ctx.storage.sql.exec("INSERT INTO kept (name, value) VALUES (?, ?) ON CONFLICT (name) DO UPDATE SET value = excluded.value", name, value);
		return value;
	}

	/**
	 * The number a visitor goes by for a day: their address mixed with a secret made that morning. The address itself is
	 * not kept, the number cannot be turned back into it, and the day after it is another. What was counted the days
	 * before goes with their secret.
	 */
	async #visitor(address: string, day: string): Promise<string> {
		let salt = this.#kept(`day/${day}`);
		if (salt === null) {
			this.#forget(day);
			salt = this.#keep(`day/${day}`, randomBase64Url(32));
			// And once more when the day is over, should no one come the next.
			await this.ctx.storage.setAlarm(Date.parse(`${day}T00:00:00Z`) + 24 * 60 * 60 * 1000 + 60_000);
		}
		const mixed = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(`${salt}/${address}`));
		return toBase64Url(new Uint8Array(mixed).slice(0, 16));
	}
}

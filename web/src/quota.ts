import { DurableObject } from "cloudflare:workers";
import { capFor, dayFor, type Product, PRODUCTS, type Taking, takenBefore } from "../shared/products.ts";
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
const before = (product: Product, of: Taking = site): number => takenBefore(of, product);

/** What the site's use of a product is read against; null when nothing holds it back. */
export const capOf = (product: Product, of: Taking = site): number | null => capFor(of, product);

/** Where the site stops asking: at its share of the month; of what is given once, shortly before its end, as the phone does (`Quota.allows`). */
function end(product: Product, of: Taking = site): number | null {
	const p = entry(product);
	const cap = capOf(product, of);
	return p.once && p.free !== null && cap !== null ? Math.min(cap, Math.floor((p.free * 95) / 100)) : cap;
}

/** A public site takes in a day no more than this part of what it may take in a month: a bad day is not the end of the month. */
const DAYS = 3;
/**
 * A visitor may take this part of the site's day. It is there so that no one takes the day from everyone else, not to
 * count what a person asks: an address is a household, an office or a phone network as often as one person, and
 * someone who looks for a place asks each service more in an hour than a small part of a small day holds.
 */
const DAY_PART = 2;
/** Of what is given once and never again, this part: each answer taken is one fewer for good. */
const ONCE_PART = 10;
/** And of nothing more than this, however much the site may take. */
const MOST_A_DAY = 5_000;
/** Nor less than this, of what the site has any of. */
const LEAST_A_DAY = 10;
/**
 * The map is drawn once for each time the page is opened, and without it the site shows nothing: an address opens it
 * this often in a day, so that one which opens it in a loop leaves the others theirs.
 */
const OWN: Partial<Record<Product, number>> = { MapboxMaps: 1_000 };

/** What all the visitors of a public site may take of a product in a day; null when nothing holds the site back. */
export function dayOf(product: Product, of: Taking = site): number | null {
	const stop = end(product, of);
	const day = dayFor(of, product);
	if (stop === null) {
		return day;
	}
	const left = stop - before(product, of);
	if (left <= 0) {
		return 0;
	}
	// A service that stops a key for the day stops it for everyone who shares it: the site keeps to its share of that day too.
	return Math.min(Math.max(LEAST_A_DAY, Math.ceil(left / DAYS)), day ?? Infinity);
}

/** What one visitor may take of a product in a day; null when nothing holds the site itself back. */
export function partOf(product: Product, of: Taking = site): number | null {
	const day = dayOf(product, of);
	if (day === null || day <= 0) {
		return day;
	}
	return Math.min(MOST_A_DAY, OWN[product] ?? Infinity, Math.max(LEAST_A_DAY, Math.ceil(day / (entry(product).once ? ONCE_PART : DAY_PART))));
}

/** The line of what all the visitors took of a product in a day, among theirs: no visitor's number is written so. */
const ALL = "all";

function period(product: Product, now: Date): string {
	return entry(product).once ? "once" : now.toISOString().slice(0, 7);
}

const dateOf = (now: Date): string => now.toISOString().slice(0, 10);

/** Whether a visitor may have what they ask for. */
export type Verdict = "ok" | /** The site has taken what it may, of the month or for good. */ "over_allowance" | /** Nothing more today: the site has had its day, or this visitor their part of it. */ "over_day";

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
		const day = dateOf(now);
		const who = await this.#visitor(address, day);
		const when = period(product, now);
		if (!this.#fits(product, when, n)) {
			return "over_allowance";
		}
		const most = dayOf(product);
		const part = partOf(product);
		if ((most !== null && this.#visit(day, ALL, product) + n > most) || (part !== null && this.#visit(day, who, product) + n > part)) {
			return "over_day";
		}
		this.#add(product, when, n);
		this.#visited(day, who, product, n);
		this.#visited(day, ALL, product, n);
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
		if (address !== null) {
			const day = dateOf(now);
			this.#visited(day, ALL, product, -n);
			if (m > 0) {
				this.#visited(day, await this.#visitor(address, day), product, -Math.min(n, m));
			}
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
			const day = dateOf(now);
			this.#visited(day, await this.#visitor(address, day), product, n);
			this.#visited(day, ALL, product, n);
		}
	}

	/** The day after, what was counted of each visitor goes with the secret their numbers were made from, whether or not anyone comes. */
	override alarm(): void {
		this.#forget(dateOf(new Date()));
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

	/** Adds [n] to what [who] took of a product in a day, or takes it back: never below nothing. */
	#visited(day: string, who: string, product: Product, n: number): void {
		this.ctx.storage.sql.exec("INSERT INTO visits (day, who, product, n) VALUES (?, ?, ?, MAX(0, ?)) ON CONFLICT (day, who, product) DO UPDATE SET n = MAX(0, n + ?)", day, who, product, n, n);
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

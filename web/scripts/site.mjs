// What a site says of itself: its addresses, its owner, its colors and where its code can be had (README.md). It is read
// from site.json, which git does not see; without one, from site.example.json, which is enough to try the site out on
// this machine and to test it. Read by the build, by the deployment and by the tools of this folder.
import { existsSync, readFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import { ids } from "../shared/generated/palettes.ts";
import { MAPS, PRODUCTS } from "../shared/products.ts";

const web = join(dirname(fileURLToPath(import.meta.url)), "..");
const OWN = join(web, "site.json");
const EXAMPLE = join(web, "site.example.json");

/** The owner of a public site, who has no page there. */
const NOBODY = { name: "", page: "", picture: "" };

/** Paths the site has other uses for. */
const TAKEN = ["api", "app", "join", "live", "login", "node_modules", "open", "place", "route", "shared", "spot"];

/** What is wrong with what a file says, one line for each; none when it can be used. */
export function faults(site) {
	const said = [];
	const text = (value, most) => typeof value === "string" && value.trim() === value && [...value].length <= most && !/[\u0000-\u001f\u007f]/.test(value);
	if (!Array.isArray(site?.domains) || site.domains.length === 0 || !site.domains.every((d) => typeof d === "string" && /^(?=.{1,253}$)(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,63}$/.test(d))) {
		said.push('"domains" is a list of host names, such as ["maps.example.org"]: no https://, no path, small letters.');
	}
	if (site?.public !== undefined && typeof site.public !== "boolean") {
		said.push('"public" is true for a site anyone may use without a password, and may be left out for a site of your own.');
	}
	const open = site?.public === true;
	if (site?.pairings !== undefined && !(Number.isSafeInteger(site.pairings) && site.pairings >= 0 && site.pairings <= 100_000 && (open || site.pairings === 0))) {
		said.push('"pairings" is how many browsers a public site lets be tied to a phone at a time: a whole number, 0 for none, and 500 when left out. A site of your own has none: its password ties them.');
	}
	const owner = site?.owner ?? NOBODY;
	if (open ? !text(owner.name, 40) : !text(owner.name, 40) || owner.name === "") {
		said.push('"owner.name" is how the owner is called on their own page: 1 to 40 characters.');
	}
	// A public site relays no position: it has no page of anyone.
	if (open && (owner.page !== "" || owner.picture !== "")) {
		said.push('A public site has no page of its owner: leave "owner" out, or its "page" and "picture" empty.');
	}
	if (owner.page !== "" && !(typeof owner.page === "string" && /^\/[a-z0-9][a-z0-9-]{0,39}$/.test(owner.page) && !TAKEN.includes(owner.page.slice(1)))) {
		said.push(`"owner.page" is the path of the owner's own page, such as "/me" (small letters, digits and -), or "" for none. Taken already: ${TAKEN.map((t) => `/${t}`).join(", ")}.`);
	}
	if (owner.picture !== "" && !(typeof owner.picture === "string" && /^\/[a-z0-9][a-z0-9_-]{0,39}\.(?:png|jpg|webp)$/.test(owner.picture))) {
		said.push('"owner.picture" names a picture put in public/, such as "/me.png" (png, jpg or webp), or is "" for none.');
	} else if (owner.picture !== "" && !existsSync(join(web, "public", owner.picture))) {
		said.push(`"owner.picture" is ${owner.picture}, and there is no public${owner.picture}.`);
	}
	if (!ids.includes(site?.theme)) {
		said.push(`"theme" is one of ${ids.join(", ")}.`);
	}
	if (site?.source !== "" && !(text(site?.source, 200) && URL.canParse(site.source) && new URL(site.source).protocol === "https:")) {
		said.push('"source" is the https address where the code of this site can be had, or "" while there is none.');
	}
	if (site?.tripadvisorSpent !== undefined && !(Number.isInteger(site.tripadvisorSpent) && site.tripadvisorSpent >= 0 && site.tripadvisorSpent <= 1_000)) {
		said.push('"tripadvisorSpent" is how many of its thousand answers the Tripadvisor key has already given elsewhere: 0 to 1000, and may be left out.');
	}
	if (site?.maps !== undefined && !(Array.isArray(site.maps) && site.maps.length > 0 && new Set(site.maps).size === site.maps.length && site.maps.every((m) => MAPS.includes(m)))) {
		said.push(`"maps" lists whose maps the site draws, among ${MAPS.join(", ")}, each once and the first being the one it opens with; left out, it draws them all.`);
	}
	if (site?.share !== undefined && !(typeof site.share === "number" && site.share > 0 && site.share <= 1)) {
		said.push('"share" is the part of each month\'s free allowance the site may take: above 0, up to 1, and 0.3 when left out.');
	}
	for (const name of ["funding", "notice"]) {
		if (site?.[name] !== undefined && !(text(site[name], 300) && /^https:\/\/[^\s"<>]+$/.test(site[name]))) {
			said.push(`"${name}" is an address that begins with https://, and may be left out: ${name === "funding" ? "where those who use the site can help pay for it" : "where the site says who runs it"}.`);
		}
	}
	const caps = site?.caps ?? {};
	if (typeof caps !== "object" || caps === null || Array.isArray(caps)) {
		said.push('"caps" gives a number of its own to some products, such as {"Grok": 300}, and may be left out.');
	} else {
		for (const [product, most] of Object.entries(caps)) {
			if (!Object.hasOwn(PRODUCTS, product)) {
				said.push(`"caps" names ${product}, which is no product. They are: ${Object.keys(PRODUCTS).join(", ")}.`);
			} else if (!(Number.isInteger(most) && most >= 0 && most <= 100_000_000)) {
				said.push(`"caps.${product}" is how many the site may take in a month (in all, of what is given once): a whole number, 0 to take none.`);
			}
		}
	}
	return said;
}

/** What a site still has of the example: it may be tried out with it, and may not go online. */
export function unset(site) {
	const example = JSON.parse(readFileSync(EXAMPLE, "utf8"));
	return [
		...(site.domains.some((d) => /(?:^|\.)example\.(?:org|com|net)$/.test(d)) ? ['"domains" is the example\'s'] : []),
		...(!site.public && site.owner.name === example.owner.name ? ['"owner.name" is the example\'s'] : []),
		// Whoever uses the site may have its code (AGPL, section 13).
		...(site.source === "" || site.source === example.source ? ['"source" does not say where the code of this site is'] : []),
	];
}

/** Whether the site has a file of its own. */
export const hasOwn = () => existsSync(OWN);

function read() {
	const path = hasOwn() ? OWN : EXAMPLE;
	let site;
	try {
		site = JSON.parse(readFileSync(path, "utf8"));
	} catch (error) {
		throw new Error(`${path} cannot be read: ${error.message}`);
	}
	const wrong = faults(site);
	if (wrong.length > 0) {
		throw new Error(`${path}:\n${wrong.map((line) => `  ${line}`).join("\n")}`);
	}
	const { domains, owner = NOBODY, theme, source, tripadvisorSpent = 0, public: open = false, maps = [...MAPS], share = 0.3, caps = {}, funding = "", notice = "", pairings = open ? 500 : 0 } = site;
	return { domains, owner: { name: owner.name, page: owner.page, picture: owner.picture }, theme, source, tripadvisorSpent, public: open, pairings, maps, share, caps, funding, notice };
}

export const site = read();

import type { Palette } from "./palette.ts";
import type { MapMaker, Product } from "./products.ts";

/**
 * What a site says of itself (site.json, README.md). The build writes it into the pages and into the Worker
 * (vite.config.ts): nothing of it is asked for while the site runs.
 */
export interface Site {
	/** The addresses the site answers at. The first is the one its tools speak to. */
	domains: string[];
	owner: {
		/** How they are called on their own page, and wherever their phone gave no name. */
		name: string;
		/** The path of their own page of a live position; empty for none. */
		page: string;
		/** Their picture, a file of `public/`; empty for none. */
		picture: string;
	};
	/** The colors of the pages anyone opens, and of the app until its owner chooses others. */
	theme: string;
	/** Where the code of this site can be had; empty while it is nowhere. */
	source: string;
	/** What the Tripadvisor key has already given elsewhere of its thousand answers for life. */
	tripadvisorSpent: number;
	/** Anyone may use the map, without a password. Such a site is the map alone: it knows nobody and relays no position. */
	public: boolean;
	/**
	 * How many browsers a public site lets be tied to a phone at a time, by a code on the screen: for each it keeps the
	 * places they share, which it cannot read. 0 for none, and on a site of one's own, where the password ties them.
	 */
	pairings: number;
	/** Whose maps the site draws; the first is the one it opens with. */
	maps: MapMaker[];
	/** The part of each month's free allowance the site may take: the rest is left to the phone, which counts apart. */
	share: number;
	/** What the site may take of a product in a month, where its share is not what is wanted; of what is given once, in all. */
	caps: Partial<Record<Product, number>>;
	/** Where those who use the site can help pay for it; empty when nowhere. */
	funding: string;
	/** Where the site says who runs it, as the law of some countries asks of a site open to all; empty when nowhere. */
	notice: string;
}

declare const __SITE__: Site;
declare const __THEME__: Palette;

export const site: Site = __SITE__;

/** The theme of the site, whole: the pages anyone opens need no other. */
export const theme: Palette = __THEME__;

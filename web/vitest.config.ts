import { cloudflareTest } from "@cloudflare/vitest-plugin";
import { defineConfig } from "vite-plus";
import { palettes } from "./shared/generated/palettes.ts";
import type { Site } from "./shared/site.ts";
import vectors from "./test/vectors.json" with { type: "json" };

/** The site the tests are run as, whatever site.json says: an owner with a page and a picture, in a theme that is not the first, with a key that has served. */
const site: Site = { domains: ["maps.example.org"], owner: { name: "Robin", page: "/robin", picture: "/robin.png" }, theme: "plum", source: "https://example.org/beyondmaps", tripadvisorSpent: 150, public: false, pairings: 0, maps: ["Mapbox", "Here", "TomTom", "Esri"], share: 0.3, caps: {}, funding: "", notice: "" };
const define = { __SITE__: JSON.stringify(site), __THEME__: JSON.stringify(palettes.plum), __HERE_STYLE__: "true" };

/** And a public one: anyone's, with Mapbox's map alone, a few answers of Topo, none of Tripadvisor, and three browsers tied to a phone at most. */
const open: Site = { domains: ["open.example.org"], owner: { name: "", page: "", picture: "" }, theme: "teal", source: "https://example.org/beyondmaps", tripadvisorSpent: 0, public: true, pairings: 3, maps: ["Mapbox"], share: 0.3, caps: { Grok: 3, TripadvisorContent: 0 }, funding: "https://example.org/support", notice: "https://example.org/notice" };

const defineOpen = { __SITE__: JSON.stringify(open), __THEME__: JSON.stringify(palettes.teal), __HERE_STYLE__: "false" };

/** The keys the tests present (test/worker/helpers.ts); a public site has neither password nor admin key. */
const keys = {
	HERE_KEY: "here-key-of-the-test-suite",
	MAPBOX_TOKEN: "pk.mapbox-token-of-the-test-suite",
	TOMTOM_KEY: "",
	ESRI_KEY: "esri-key-of-the-test-suite",
	YELP_KEY: "yelp-key-of-the-test-suite",
	TRIPADVISOR_KEY: "tripadvisor-key-of-the-test-suite",
	ACCUWEATHER_KEY: "accuweather-key-of-the-test-suite",
	GROK_KEY: "grok-key-of-the-test-suite",
};

export default defineConfig({
	test: {
		projects: [
			{
				// The server, in the runtime it is deployed in.
				define,
				plugins: [
					cloudflareTest({
						config: true,
						miniflare: {
							bindings: {
								ADMIN_KEY: "admin-key-of-the-test-suite",
								// What the password of the known answers leaves behind (scripts/vectors.mjs).
								PASSWORD: JSON.stringify({ salt: vectors.account.salt, iterations: vectors.account.iterations, proofHash: vectors.account.proofHash }),
								...keys,
							},
						},
					}),
				],
				test: { name: "server", include: ["test/worker/**/*.test.ts"] },
			},
			{
				// The same server, as a public site.
				define: defineOpen,
				plugins: [cloudflareTest({ config: true, miniflare: { bindings: { ADMIN_KEY: "", PASSWORD: "", ...keys } } })],
				test: { name: "open", include: ["test/open/**/*.test.ts"] },
			},
			{
				// What was ported from the app, with the made-up answers of ../testdata.
				define,
				test: { name: "logic", environment: "node", include: ["test/logic/**/*.test.ts"] },
			},
			{
				// And the app of a public site.
				define: defineOpen,
				test: { name: "open-logic", environment: "node", include: ["test/open-logic/**/*.test.ts"] },
			},
		],
	},
});

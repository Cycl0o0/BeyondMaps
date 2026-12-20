import { bindings, defineConfig, exports } from "cf/config";
import { site } from "./scripts/site.mjs";
import * as entrypoint from "./src/index.ts" with { type: "cf-worker" };

export default defineConfig({
	worker: {
		name: "beyondmaps",
		compatibilityDate: "2026-12-08",
		entrypoint,
		// The addresses of the site (site.json), and the only ones: no workers.dev URL, no preview URLs.
		domains: site.domains,
		workersDev: false,
		previewUrls: false,
		assets: {
			// Every file goes by the Worker, which knows who may have it.
			runWorkerFirst: true,
			notFoundHandling: "none",
		},
		observability: {
			enabled: true,
			logs: {
				enabled: true,
				// Invocation logs record request URLs, and those say what is looked at on the map.
				// The Worker writes its own log lines instead (src/util.ts).
				invocationLogs: false,
			},
			// Nor traces: they record the requests to the services, whose addresses hold the keys.
			traces: { enabled: false },
			redactQueryString: true,
		},
		env: {
			ASSETS: bindings.assets(),
			// All set outside this file: `npm run password` and `npm run keys` write maps.secrets.json for the
			// deployment, and `.dev.vars` for `cf dev`.
			// {"salt","iterations","proofHash"}: what the password left behind (CONTRACT.md).
			PASSWORD: bindings.secret(),
			MAPBOX_TOKEN: bindings.secret(),
			HERE_KEY: bindings.secret(),
			TOMTOM_KEY: bindings.secret(),
			ESRI_KEY: bindings.secret(),
			YELP_KEY: bindings.secret(),
			TRIPADVISOR_KEY: bindings.secret(),
			// The weather: AccuWeather.
			ACCUWEATHER_KEY: bindings.secret(),
			// Topo, the assistant: xAI's Grok.
			GROK_KEY: bindings.secret(),
			// Guards the invitations of other people (scripts/members.mjs). Without it there are none.
			ADMIN_KEY: bindings.secret(),
			// The pace of a visitor of a public site (src/visitor.ts): what they ask one by one, and the tiles and
			// pictures that come by the dozen. Counted where they are, by where they ask from. The numbers name the
			// counters within the account: any two that nothing else of it uses.
			ASKS: bindings.rateLimit({ namespace: "7301", simple: { limit: 300, period: 60 } }),
			BULK: bindings.rateLimit({ namespace: "7302", simple: { limit: 1500, period: 60 } }),
		},
		exports: {
			Share: exports.durableObject({ storage: "sqlite" }),
			Registry: exports.durableObject({ storage: "sqlite" }),
			Account: exports.durableObject({ storage: "sqlite" }),
			Counter: exports.durableObject({ storage: "sqlite" }),
			Pairings: exports.durableObject({ storage: "sqlite" }),
		},
	},
});

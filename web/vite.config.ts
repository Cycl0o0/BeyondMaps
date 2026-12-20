import { existsSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { cloudflare } from "@cloudflare/vite-plugin";
import solid from "vite-plugin-solid";
import { defineConfig } from "vite-plus";
import { site } from "./scripts/site.mjs";
import { type PaletteId, palettes } from "./shared/generated/palettes.ts";
import type { Shades } from "./shared/palette.ts";

/** Where the app is, whatever this folder is called. */
const APP = fileURLToPath(new URL("./app", import.meta.url));

/**
 * Where a built file goes tells who may have it (src/pages.ts): `/app/` is behind the password, `/open/` is what the
 * page that asks for it, that of a live position and that of an invitation are made of, with the libraries they share.
 */
const isPrivate = (modules: readonly string[]) => modules.some((id) => id.startsWith(`${APP}/`) || id.startsWith(`${APP}.html`));

/** The theme of the site (site.json): that of the pages anyone opens, and of the app until its owner chooses another. */
const theme = palettes[site.theme as PaletteId];

/** Writes that theme into the pages, where `theme:light.fill` stands for one of its colors: they are right before any script has run. */
const dressed = {
	name: "site-theme",
	transformIndexHtml: (html: string) =>
		html.replace("<html ", `<html data-palette="${site.theme}" `).replace(/theme:(light|dark)\.(\w+)/g, (_, mode: "light" | "dark", role: keyof Shades) => String(theme[mode][role])),
};

/** What the app's page says of itself where it is anyone's. */
const ABOUT = "Places, routes, public transport and traffic on one map, asked of several map services at once. Free software.";

/** On a public site the app is what people come for: its page may be listed, and says what it is (src/pages.ts). */
const listed = {
	name: "site-listed",
	transformIndexHtml: (html: string, page: { path: string }) =>
		site.public && page.path.endsWith("/app.html")
			? html.replace('<meta name="robots" content="noindex, nofollow" />', `<meta name="description" content="${ABOUT}" />\n\t\t<meta property="og:title" content="BeyondMaps" />\n\t\t<meta property="og:description" content="${ABOUT}" />`)
			: html,
};

/** HERE's style is fetched with one's own key, or is not there (README.md): the app is told which, and offers its map or not. */
const hereStyle = existsSync(new URL("./public/app/here/berlin-day.json", import.meta.url));

export default defineConfig({
	plugins: [solid({ include: /\.tsx$/ }), cloudflare(), dressed, listed],
	// What the site says of itself, written into the pages and into the Worker (shared/site.ts).
	define: { __SITE__: JSON.stringify(site), __THEME__: JSON.stringify(theme), __HERE_STYLE__: JSON.stringify(hereStyle) },
	// Mapbox's map draws with a worker of its own, which the server knows by this name.
	worker: {
		format: "es",
		rollupOptions: { output: { entryFileNames: "open/mapbox-gl-worker-[hash].js", chunkFileNames: "open/[name]-[hash].js" } },
	},
	environments: {
		client: {
			build: {
				target: "es2023",
				// Nothing is written inside the pages: their policy lets no script in but files.
				modulePreload: { polyfill: false },
				assetsInlineLimit: 0,
				sourcemap: false,
				rollupOptions: {
					input: { login: "login.html", live: "live.html", join: "join.html", spot: "spot.html", app: "app.html" },
					output: {
						entryFileNames: (chunk) => `${chunk.name === "app" ? "app" : "open"}/[name]-[hash].js`,
						chunkFileNames: (chunk) => `${isPrivate(chunk.moduleIds) ? "app" : "open"}/[name]-[hash].js`,
						assetFileNames: (asset) => `${asset.originalFileNames.length > 0 && asset.originalFileNames.every((name) => /^app(?:\/|\.html)/.test(name)) ? "app" : "open"}/[name]-[hash][extname]`,
					},
				},
			},
		},
	},
	fmt: { useTabs: true, printWidth: 180 },
	lint: { options: { typeAware: true, typeCheck: true } },
});

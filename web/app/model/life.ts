import { createEffect, untrack } from "solid-js";
import { whenSignedOut } from "../data/http.ts";
import { fix, startPosition } from "../state/position.ts";
import { dark, shades } from "../state/look.ts";
import { site } from "../../shared/site.ts";
import { isPaired } from "../state/pairing.ts";
import { followVault, keepHere } from "../state/vault.ts";
import { settings } from "../state/settings.ts";
import { saved } from "../state/places.ts";
import { language } from "../words.ts";
import { lookAround } from "./here.ts";
import { forgetTimes, refreshHome } from "./home.ts";
import { openAsked } from "./links.ts";
import { followMap } from "./map.ts";
import { beginPairing } from "./pairing.ts";
import { followPhone } from "./phone.ts";
import { followHistory, panel } from "./stack.ts";
import { refreshRentalsPanel } from "./rentals.ts";
import { refreshStop } from "./transit.ts";
import { followWeather, lookAtSky, refreshWeather } from "./weather.ts";

const TICK_MS = 5_000;

/** What the panel on top asks again by itself, for as long as it is looked at. */
function tick(): void {
	const p = panel();
	if (p.type === "home") refreshHome(p);
	else if (p.type === "stop") refreshStop(p);
	else if (p.type === "rentals") refreshRentalsPanel(p);
	else if (p.type === "here") lookAround(p);
	else if (p.type === "weather") refreshWeather(p);
	lookAtSky();
}

/** Starts everything that lives as long as the page. */
export function begin(): void {
	// The session is over: the page asks for the password. A public site has neither.
	if (!site.public) whenSignedOut(() => location.reload());
	createEffect(() => {
		document.documentElement.dataset.theme = dark() ? "dark" : "light";
		document.documentElement.dataset.palette = settings().palette;
		document.documentElement.lang = language();
		// The bars of the browser take the ground of the map.
		for (const meta of document.querySelectorAll<HTMLMetaElement>('meta[name="theme-color"]')) meta.content = shades().ground;
	});
	followHistory();
	followMap();
	if (site.public) {
		keepHere(isPaired);
		beginPairing();
	} else {
		followVault();
		followPhone();
	}
	followWeather();
	void startPosition();
	createEffect(() => {
		fix();
		panel();
		untrack(tick);
	});
	// Another way of travelling, or other places: the minutes under them change too.
	createEffect(() => {
		settings().mode;
		saved();
		untrack(() => {
			forgetTimes();
			tick();
		});
	});
	setInterval(() => !document.hidden && tick(), TICK_MS);
	document.addEventListener("visibilitychange", () => !document.hidden && tick());
	openAsked();
}

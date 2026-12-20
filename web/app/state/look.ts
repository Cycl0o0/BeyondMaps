import { createMemo, createRoot, createSignal } from "solid-js";
import { palettes } from "../../shared/generated/palettes.ts";
import type { Palette, Shades } from "../../shared/palette.ts";
import { settings } from "./settings.ts";

/** How the app is drawn: for the night or for the day, and in which theme. */

const system = matchMedia("(prefers-color-scheme: dark)");
const [systemDark, setSystemDark] = createSignal(system.matches);
system.addEventListener("change", (e) => setSystemDark(e.matches));

/** The app is drawn for the night, or for the day. */
export const dark = createRoot(() => createMemo(() => (settings().theme === "System" ? systemDark() : settings().theme === "Dark")));

/** The theme that was chosen. */
export const palette = (): Palette => palettes[settings().palette];

/** Its colors at this hour: what the styles cannot give, the map and what is painted on it. */
export const shades = createRoot(() => createMemo((): Shades => palette()[dark() ? "dark" : "light"]));

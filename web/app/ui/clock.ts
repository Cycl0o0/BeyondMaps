import { createRoot, createSignal } from "solid-js";
import { duration as written } from "../core/format.ts";
import { language, say } from "../words.ts";

/** The present, renewed every ten seconds: minutes count down without asking anyone. */
export const now = createRoot(() => {
	const [time, set] = createSignal(Date.now());
	setInterval(() => set(Date.now()), 10_000);
	document.addEventListener("visibilitychange", () => !document.hidden && set(Date.now()));
	return time;
});

/** `12 min`, `1 h 05`, in the language of the app. */
export const duration = (seconds: number): string => written(seconds, language() === "fr");

/** How old an answer is: `à l’instant`, `il y a 2 min`. */
export function age(since: number): string {
	const seconds = Math.max(0, Math.floor((now() - since) / 1000));
	return seconds < 25 ? say("just_now") : seconds < 60 ? say("seconds_ago", seconds) : say("ago", duration(seconds));
}

/** Whole minutes from now, below zero once it has gone. */
export const minutesTo = (time: number): number => Math.floor((Math.floor(time / 1000) - Math.floor(now() / 1000)) / 60);

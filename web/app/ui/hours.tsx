import { Show } from "solid-js";
import { clock, type OpeningHours, status } from "../core/hours.ts";
import { dayName, say } from "../words.ts";
import { now } from "./clock.ts";

/** Whether a place is open, what comes next, and the color that goes with it. */
export function statusWords(hours: OpeningHours): { state: string; rest: string | null; look: "open" | "late" | "closed" } {
	const s = status(hours, new Date(now()));
	if (s.state === "always") return { state: say("open"), rest: say("always_open"), look: "open" };
	if (s.state === "open") return { state: say(s.minutesLeft <= 45 ? "closes_soon" : "open"), rest: say("until", clock(s.at)), look: s.minutesLeft <= 45 ? "late" : "open" };
	const rest = s.at === null ? null : s.inDays === 0 ? say("opens_at", clock(s.at)) : say("opens_on", dayName(s.at.day), clock(s.at));
	return { state: say("closed"), rest, look: "closed" };
}

/** `Open · until 19:30`, in the color of the state. */
export const HoursLine = (p: { hours: OpeningHours; class: "small" | "row" }) => {
	const words = () => statusWords(p.hours);
	return (
		<span class={`${p.class} hours-line clip`}>
			<span class="state" data-look={words().look}>
				{words().state}
			</span>
			<Show when={words().rest}>{(rest) => <span class="soft"> · {rest()}</span>}</Show>
		</span>
	);
};

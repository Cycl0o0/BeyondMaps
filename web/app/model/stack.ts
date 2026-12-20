import { batch, createSignal } from "solid-js";
import { homePanel, type HomePanel, type Panel } from "../panels.ts";
import { card } from "./card.ts";

/** The panels one went through, the last on top: what the card shows. */
const [panels, setPanels] = createSignal<Panel[]>([homePanel()]);
/** Whether the last move went further in, or back. */
const [deeper, setDeeper] = createSignal(true);
/** A short message over the map. */
const [message, setMessage] = createSignal<string | null>(null);
export { deeper, message, panels };

export const panel = (): Panel => panels().at(-1)!;
export const homeOf = (): HomePanel => panels()[0] as HomePanel;
export const tell = (text: string | null): void => void setMessage(text);

/** The nearest panel of a type under the one shown, itself included. */
export const below = <T extends Panel["type"]>(type: T): Extract<Panel, { type: T }> | undefined => panels().findLast((p) => p.type === type) as Extract<Panel, { type: T }> | undefined;
export const isShown = (p: Panel): boolean => panel() === p;
export const isOpen = (p: Panel): boolean => panels().includes(p);

// ----- what a panel asks for is given up when it asks again, or leaves -----

const asking = new WeakMap<Panel, AbortController>();

export function giveUp(p: Panel): void {
	asking.get(p)?.abort();
	asking.delete(p);
}

export function ask(p: Panel): AbortSignal {
	giveUp(p);
	const own = new AbortController();
	asking.set(p, own);
	return own.signal;
}

// ----- moving between panels -----

function take(next: Panel[], further: boolean): void {
	for (const p of panels()) if (!next.includes(p)) giveUp(p);
	batch(() => {
		setDeeper(further);
		setPanels(next);
	});
	card.settle(next.at(-1)!.detent);
}

/** Those the browser's Forward would bring again. */
let ahead: Panel[] = [];

export function push(next: Panel): void {
	ahead = [];
	take([...panels(), next], true);
	follow();
}

export function replace(next: Panel): void {
	take([...panels().slice(0, -1), next], true);
}

/** Takes the panel on top away before another comes in its place: nothing moves. */
export function drop(): void {
	giveUp(panel());
	setPanels(panels().slice(0, -1));
}

export function back(): boolean {
	if (panels().length <= 1) return false;
	ahead.push(panel());
	take(panels().slice(0, -1), false);
	follow();
	return true;
}

export function home(): void {
	ahead = [];
	take(panels().slice(0, 1), false);
	follow();
}

/** Goes back until [p] is on top. */
export function backTo(p: Panel): void {
	if (!isOpen(p)) return;
	ahead = [];
	take(panels().slice(0, panels().indexOf(p) + 1), false);
	follow();
}

/** What Escape does: one panel back, and from the first one, the card back to its middle height. */
export function escape(): void {
	if (!back() && card.target !== "Half") card.settle("Half");
}

// ----- the browser's own Back and Forward -----

/** How deep the browser's history stands: one entry for each panel over the first. */
let depth = 0;

function follow(): void {
	const now = panels().length - 1;
	if (now > depth) for (let d = depth + 1; d <= now; d++) history.pushState({ depth: d }, "");
	else if (now < depth) history.go(now - depth);
	depth = now;
}

export function followHistory(): void {
	history.replaceState({ depth: 0 }, "");
	addEventListener("popstate", (event) => {
		const asked = typeof event.state?.depth === "number" ? (event.state.depth as number) : 0;
		const now = panels().length - 1;
		depth = asked;
		if (asked < now) {
			ahead.push(...panels().slice(asked + 1).reverse());
			take(panels().slice(0, asked + 1), false);
		} else if (asked > now) {
			const again = ahead.splice(-(asked - now)).reverse();
			if (again.length > 0) take([...panels(), ...again], true);
			// Nothing to show there any more: the history is brought back to where the card is.
			if (again.length < asked - now) history.go(now + again.length - asked);
		}
	});
}

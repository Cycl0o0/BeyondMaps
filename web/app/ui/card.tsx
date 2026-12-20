import { createEffect, type JSX, onCleanup, onMount } from "solid-js";
import { card } from "../model/card.ts";
import { panel } from "../model/stack.ts";
import type { Panel } from "../panels.ts";
import { say } from "../words.ts";

/** From this width the card stands beside the map. */
export const WIDE = 600;
const MARGIN = 8;

const size = (name: string) => Number.parseFloat(getComputedStyle(document.documentElement).getPropertyValue(name)) || 0;
/** What the bars of the system take at the top and at the bottom. */
export const bars = () => ({ top: size("--bar-top"), bottom: size("--bar-bottom") });

/**
 * The card over the map. In a narrow window it floats at the bottom and is pulled up and down; in a wide one it stands at
 * the left of the map (ui/Card.kt).
 */
export function FloatingCard(p: { children: JSX.Element }) {
	let box!: HTMLElement;
	onMount(() => {
		const measure = () => {
			const wide = innerWidth >= WIDE;
			const { top, bottom } = bars();
			card.measure({ wide, full: innerHeight - top - MARGIN - (wide ? Math.max(bottom, MARGIN) : MARGIN) });
		};
		measure();
		addEventListener("resize", measure);
		onCleanup(() => removeEventListener("resize", measure));
		pull(box);
	});
	createEffect(() => {
		box.style.height = `${card.height}px`;
	});
	createEffect(() => box.style.setProperty("--full", `${card.full}px`));
	return (
		<section class="card" ref={box} data-wide={card.wide ? "" : undefined} data-at={card.target} aria-label="BeyondMaps">
			<div class="card-inside">
				<button type="button" class="card-handle" aria-label={say("card_handle")} aria-expanded={card.target !== "Peek"} onClick={() => card.next()} onKeyDown={keys} />
				{p.children}
			</div>
		</section>
	);
}

/** Up and down on the handle: a height more, a height less. */
function keys(e: KeyboardEvent): void {
	const up = e.key === "ArrowUp";
	if (!up && e.key !== "ArrowDown") return;
	e.preventDefault();
	card.settle(up ? (card.target === "Peek" && !card.wide ? "Half" : "Full") : card.target === "Full" && !card.wide ? "Half" : "Peek");
}

/**
 * The head and the body of a panel. The head stays when the card is folded; the body scrolls under it. A [foot], where
 * one writes, stays at the edge of what shows of the card.
 */
export function PanelFrame(p: { of: Panel; head: JSX.Element; children: JSX.Element; foot?: JSX.Element }) {
	let head!: HTMLDivElement;
	let body!: HTMLDivElement;
	const foot = p.foot;
	// With a foot, the panel ends where the card is cut: what is under its edge is laid out above it.
	if (foot)
		createEffect(() => {
			const box = head.parentElement;
			const hidden = card.wide ? 0 : Math.max(0, Math.round(card.full - card.height));
			box?.style.setProperty("--hidden", `${hidden}px`);
			box?.toggleAttribute("data-cut", hidden > 0);
		});
	onMount(() => {
		// The head of each panel tells its height: it is what stays when the card is folded.
		const watch = new ResizeObserver(() => {
			if (panel() === p.of) card.measure({ head: head.offsetHeight + 18 + (card.wide ? 8 : Math.max(bars().bottom, 10)) });
		});
		watch.observe(head);
		body.scrollTop = scrolled.get(p.of) ?? 0;
		onCleanup(() => watch.disconnect());
	});
	return (
		<>
			<div class="panel-head" ref={head}>
				{p.head}
			</div>
			<div class="panel-body" ref={body} data-footed={foot ? "" : undefined} onScroll={() => scrolled.set(p.of, body.scrollTop)} onFocusIn={reveal}>
				{p.children}
			</div>
			{foot && <div class="panel-foot">{foot}</div>}
		</>
	);
}

/** How far each panel was scrolled, so that going back finds it as it was left. */
const scrolled = new WeakMap<Panel, number>();

/** What the keyboard reaches below the edge of the card opens it. */
function reveal(e: FocusEvent): void {
	const on = e.target as HTMLElement;
	if (card.wide || card.target === "Full" || !on.matches(":focus-visible")) return;
	if (on.getBoundingClientRect().bottom > innerHeight - MARGIN - 4) card.settle("Full");
}

/**
 * The card under a finger: its handle and its head move it anywhere; its body first opens the card, then scrolls, and
 * pulled down from its top it closes it. A mouse takes it by the handle.
 */
function pull(box: HTMLElement): void {
	let last = 0;
	let from = { x: 0, y: 0 };
	let mode: "unknown" | "drag" | "scroll" | "aside" = "aside";
	let body: HTMLElement | null = null;
	let trail: [time: number, y: number][] = [];
	const speed = () => {
		const now = trail.at(-1);
		const before = trail.find(([t]) => now && now[0] - t < 100);
		return now && before && now[0] > before[0] ? ((now[1] - before[1]) / (now[0] - before[0])) * 1000 : 0;
	};
	const follow = (y: number, time: number) => {
		const took = card.drag(y - last);
		// Open to the top, it goes on by scrolling what is in it.
		if (took !== y - last && body && y < last) body.scrollTop -= y - last - took;
		last = y;
		trail = [...trail.slice(-8), [time, y]];
	};

	box.addEventListener("touchstart", (e) => {
		const t = e.touches[0]!;
		mode = e.touches.length === 1 && !(e.target as HTMLElement).closest("input, [data-own-drag]") ? "unknown" : "aside";
		from = { x: t.clientX, y: t.clientY };
		last = t.clientY;
		trail = [[e.timeStamp, last]];
		body = (e.target as HTMLElement).closest<HTMLElement>(".panel-body");
	}, { passive: true });
	box.addEventListener(
		"touchmove",
		(e) => {
			const t = e.touches[0]!;
			if (mode === "unknown") {
				const dx = Math.abs(t.clientX - from.x);
				const dy = t.clientY - from.y;
				if (dx < 3 && Math.abs(dy) < 3) return;
				const scrolls = body !== null && body.scrollTop > 0 && dy > 0;
				const open = card.wide || card.height >= card.full - 1;
				mode = dx > Math.abs(dy) ? "aside" : scrolls || (open && body !== null && dy < 0) || (card.wide && body !== null) ? "scroll" : "drag";
			}
			if (mode !== "drag") return;
			if (e.cancelable) e.preventDefault();
			follow(t.clientY, e.timeStamp);
		},
		{ passive: false },
	);
	const end = () => {
		if (mode === "drag") card.release(speed());
		mode = "aside";
	};
	box.addEventListener("touchend", end);
	box.addEventListener("touchcancel", end);

	// The mouse takes the handle.
	const handle = box.querySelector<HTMLElement>(".card-handle")!;
	let moved = false;
	handle.addEventListener("pointerdown", (e) => {
		if (e.pointerType !== "mouse" || e.button !== 0) return;
		handle.setPointerCapture(e.pointerId);
		last = e.clientY;
		moved = false;
		body = null;
		trail = [[e.timeStamp, last]];
	});
	handle.addEventListener("pointermove", (e) => {
		if (!handle.hasPointerCapture(e.pointerId) || (!moved && Math.abs(e.clientY - trail[0]![1]) < 4)) return;
		moved = true;
		follow(e.clientY, e.timeStamp);
	});
	handle.addEventListener("pointerup", (e) => {
		if (moved && e.pointerType === "mouse") card.release(speed());
	});
	// Letting go after a pull is not a click.
	handle.addEventListener("click", (e) => {
		if (moved) e.stopImmediatePropagation();
		moved = false;
	}, { capture: true });

	// A wheel opens the card before it scrolls what is in it, as a finger does.
	let turned = 0;
	box.addEventListener(
		"wheel",
		(e) => {
			const fresh = e.timeStamp - turned > 250;
			turned = e.timeStamp;
			if (card.wide || Math.abs(e.deltaY) <= Math.abs(e.deltaX)) return;
			const inside = (e.target as HTMLElement).closest<HTMLElement>(".panel-body");
			if (e.deltaY > 0 && card.target !== "Full") {
				e.preventDefault();
				if (fresh) card.settle(card.target === "Peek" ? "Half" : "Full");
			} else if (e.deltaY < 0 && fresh && (!inside || inside.scrollTop <= 0) && card.target !== "Peek") {
				e.preventDefault();
				card.settle(card.target === "Full" ? "Half" : "Peek");
			}
		},
		{ passive: false },
	);
}

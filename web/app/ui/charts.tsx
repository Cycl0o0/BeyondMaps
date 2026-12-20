import { createSignal, For, onCleanup, onMount, Show } from "solid-js";
import type { Profile } from "../data/ground.ts";
import { type Route, isWalk, legSeconds } from "../core/route.ts";
import { format, say } from "../words.ts";
import { contrast } from "../../shared/palette.ts";
import { shades } from "../state/look.ts";

// One series each: no legend, the line and the bars in the accent of the theme, everything else in the inks of the text
// (ui/Charts.kt).

/** The width an element is given, in pixels: charts are drawn to it. */
function width(element: () => Element): () => number {
	const [value, set] = createSignal(0);
	onMount(() => {
		const watch = new ResizeObserver(([entry]) => set(entry!.contentRect.width));
		watch.observe(element());
		onCleanup(() => watch.disconnect());
	});
	return value;
}

/** Follows a finger along a chart, a mouse over it, and the arrows of the keyboard; [read] is given where, from 0 to 1. */
function along(read: (at: number | null) => void, step: (by: 1 | -1) => void) {
	const at = (e: PointerEvent) => {
		const box = (e.currentTarget as Element).getBoundingClientRect();
		read(Math.min(1, Math.max(0, (e.clientX - box.left) / box.width)));
	};
	return {
		"data-own-drag": "",
		onPointerDown: at,
		onPointerMove: (e: PointerEvent) => (e.pointerType === "mouse" || e.buttons > 0) && at(e),
		onPointerLeave: () => read(null),
		onKeyDown: (e: KeyboardEvent) => {
			if (e.key !== "ArrowLeft" && e.key !== "ArrowRight") return;
			e.preventDefault();
			step(e.key === "ArrowRight" ? 1 : -1);
		},
		onBlur: () => read(null),
	};
}

const HEIGHT = 92;
/** A flat route stays flat: the scale covers at least this many meters. */
const LEAST = 40;

/** The hills of a route: meters from its start across, meters above the sea up. What points at it reads the height there. */
export function HillChart(p: { of: Profile; described: string }) {
	let plot!: SVGSVGElement;
	const wide = width(() => plot);
	const [picked, setPicked] = createSignal<number | null>(null);
	const points = () => p.of.points;
	const first = () => points()[0]![0];
	const length = () => Math.max(1e-9, points().at(-1)![0] - first());
	const floor = () => p.of.min - 4;
	const span = () => Math.max((p.of.max - floor()) * 1.06, LEAST);
	const place = ([x, h]: [number, number]): [number, number] => [((x - first()) / length()) * wide(), HEIGHT - ((h - floor()) / span()) * (HEIGHT - 6)];
	const line = () => points().map((point) => place(point).map((v) => v.toFixed(1)).join(" ")).join("L");
	const at = () => {
		const i = picked();
		return i === null ? null : points()[i]!;
	};
	const told = () => at()?.[1] ?? p.of.max;
	return (
		<div class="chart">
			<p class="chart-told figures">
				<span class="chart-value">{String(format().elevation(told()))}</span>
				<Show when={at()}>{(point) => <span class="soft">{String(format().distance(point()[0]))}</span>}</Show>
			</p>
			<svg
				ref={plot}
				class="chart-plot"
				height={HEIGHT}
				role="img"
				tabIndex={0}
				aria-label={p.described}
				{...along(
					(x) => {
						if (x === null) return setPicked(null);
						const wanted = first() + x * length();
						const i = points().findIndex(([a]) => a >= wanted);
						setPicked(i < 0 ? points().length - 1 : i);
					},
					(by) => setPicked(Math.min(points().length - 1, Math.max(0, (picked() ?? (by > 0 ? -1 : points().length)) + by))),
				)}
			>
				<For each={[0.5, HEIGHT / 2, HEIGHT - 0.5]}>{(y) => <line class="chart-grid" x1="0" x2={wide()} y1={y} y2={y} />}</For>
				<Show when={wide() > 0}>
					<path class="chart-area" d={`M${line()}L${wide()} ${HEIGHT}L0 ${HEIGHT}Z`} />
					<path class="chart-line" d={`M${line()}`} />
					<Show when={at()}>
						{(point) => (
							<>
								<line class="chart-cursor" x1={place(point())[0]} x2={place(point())[0]} y1="0" y2={HEIGHT} />
								<circle class="chart-halo" cx={place(point())[0]} cy={place(point())[1]} r="7" />
								<circle class="chart-dot" cx={place(point())[0]} cy={place(point())[1]} r="5" />
							</>
						)}
					</Show>
				</Show>
			</svg>
			<p class="chart-ends small soft">
				<span>{String(format().distance(first()))}</span>
				<span>{String(format().distance(points().at(-1)![0]))}</span>
			</p>
		</div>
	);
}

/** How busy a place usually is, hour by hour, for one day. The current hour stands out; pointing at a bar names it. */
export function CrowdChart(p: { hours: number[]; now: number }) {
	let plot!: SVGSVGElement;
	const wide = width(() => plot);
	const [picked, setPicked] = createSignal<number | null>(null);
	const first = () => Math.max(0, p.hours.findIndex((v) => v > 0));
	const last = () => Math.max(first(), p.hours.findLastIndex((v) => v > 0));
	const shown = () => Array.from({ length: last() - first() + 1 }, (_, i) => first() + i);
	const told = () => picked() ?? (p.now >= first() && p.now <= last() ? p.now : null);
	const level = (h: number) => [say("crowd_quiet"), say("crowd_some"), say("crowd_busy"), say("crowd_very")][Math.min(3, Math.floor((p.hours[h] ?? 0) / 26))];
	const slot = () => wide() / shown().length;
	const bar = () => Math.min(slot() - 2, 22);
	const TALL = 66;
	return (
		<div class="chart">
			<p class="figures chart-told">{told() === null ? "" : `${told()} h · ${level(told()!)}`}</p>
			<svg
				ref={plot}
				class="chart-plot crowd-plot"
				height={TALL}
				role="img"
				tabIndex={0}
				aria-label={shown().map((h) => `${h} h: ${level(h)}`).join(", ")}
				{...along(
					(x) => setPicked(x === null ? null : first() + Math.min(shown().length - 1, Math.floor(x * shown().length))),
					(by) => setPicked(Math.min(last(), Math.max(first(), (told() ?? first()) + by))),
				)}
			>
				<line class="chart-grid" x1="0" x2={wide()} y1={TALL - 0.5} y2={TALL - 0.5} />
				<Show when={wide() > 0}>
					<For each={shown()}>
						{(h) => {
							const tall = () => (TALL * (p.hours[h] ?? 0)) / 100;
							const x = () => (h - first()) * slot() + (slot() - bar()) / 2;
							const r = () => Math.min(4, tall(), bar() / 2);
							return (
								<Show when={tall() > 0}>
									<path class="crowd-bar" data-on={h === told() ? "" : undefined} d={`M${x()} ${TALL}v${r() - tall()}a${r()} ${r()} 0 0 1 ${r()} ${-r()}h${bar() - 2 * r()}a${r()} ${r()} 0 0 1 ${r()} ${r()}V${TALL}Z`} />
								</Show>
							);
						}}
					</For>
				</Show>
			</svg>
			<p class="chart-ends small soft">
				<For each={[...new Set([first(), Math.floor((first() + last()) / 2), last()])]}>{(h) => <span>{h} h</span>}</For>
			</p>
		</div>
	);
}

// ----- a trip, to the scale of its minutes -----

interface Part {
	seconds: number;
	/** Null for a walk or a wait; empty for a line without a color of its own. */
	color: string | null;
}

/** Walks, waits and rides, each with its length. */
function parts(route: Route): Part[] {
	const out: Part[] = [];
	let last: number | null = null;
	for (const leg of route.legs) {
		const wait = last === null ? 0 : (leg.departure - last) / 1000;
		if (wait > 20) out.push({ seconds: wait, color: null });
		out.push({ seconds: legSeconds(leg), color: isWalk(leg) ? null : (leg.color ?? "") });
		last = leg.arrival;
	}
	return out;
}

/** Each ride as long as it lasts, in the color of its line; walks and waits as thin dotted stretches between them. */
export function TripBar(p: { of: Route }) {
	let bar!: SVGSVGElement;
	const wide = width(() => bar);
	const drawn = () => {
		const all = parts(p.of);
		const total = Math.max(1, all.reduce((n, part) => n + part.seconds, 0));
		const room = wide() - 2 * (all.length - 1);
		let x = 0;
		return all.map((part) => {
			const w = (part.seconds / total) * room;
			const at = x;
			x += w + 2;
			return { ...part, x: at, w };
		});
	};
	const dots = (x: number, w: number) => Array.from({ length: Math.max(0, Math.ceil((w - 3) / 6)) }, (_, i) => x + 2 + i * 6);
	return (
		<svg ref={bar} class="trip-bar" height="10" aria-hidden="true">
			<Show when={wide() > 0}>
				<For each={drawn()}>
					{(part) => (
						<Show when={part.color !== null} fallback={<For each={dots(part.x, part.w)}>{(x) => <circle class="trip-dot" cx={x} cy="5" r="1.5" />}</For>}>
							<rect
								class="trip-ride"
								data-plain={part.color === "" ? "" : undefined}
								data-faint={contrast(part.color || shades().other, shades().card) < 1.5 ? "" : undefined}
								x={part.x}
								width={Math.max(4, part.w)}
								height="10"
								rx="5"
								fill={part.color || undefined}
							/>
						</Show>
					)}
				</For>
			</Show>
		</svg>
	);
}

import "./app.css";
import { createEffect, createSignal, For, type JSX, on, onCleanup, onMount, Show } from "solid-js";
import * as icons from "../../shared/generated/icons.ts";
import { ServiceError } from "../data/http.ts";
import { credit } from "../map/bases.ts";
import { mapAccess, openMaps } from "../graph.ts";
import { card } from "../model/card.ts";
import { chooseFloor, floor, floors, locate, map, start } from "../model/map.ts";
import { heardScanned, pairScanned } from "../model/pairing.ts";
import { openSearch, searchHere } from "../model/search.ts";
import { sky } from "../model/weather.ts";
import { deeper, escape, message, panel, tell } from "../model/stack.ts";
import { openMapPanel } from "../model/yours.ts";
import type { Panel, ResultsPanel } from "../panels.ts";
import { askPosition, permission } from "../state/position.ts";
import { settings } from "../state/settings.ts";
import { failureText, say } from "../words.ts";
import { bars, FloatingCard } from "./card.tsx";
import { Icon, WordButton } from "./components.tsx";
import { Dialog, DialogButton } from "./menu.tsx";
import { contentOf } from "./panels.tsx";
import { WeatherChip } from "./weather.tsx";

/** The one screen: the map, and over it the card (ui/App.kt). */
export function App() {
	// The map keeps its center in what the card leaves free, at rest.
	const covered = () => (card.wide ? 0 : Math.min(card.at(card.target), card.at("Half")));
	createEffect(() => {
		const { top, bottom } = bars();
		map.setInsets(card.wide ? { left: 408, top, right: 0, bottom } : { left: 0, top: top + 8, right: 0, bottom: covered() + 8 });
	});
	onMount(() => {
		addEventListener("keydown", keys);
		onCleanup(() => removeEventListener("keydown", keys));
	});
	return (
		<main class="app" data-wide={card.wide ? "" : undefined}>
			<MapSurface />
			<Credit covered={covered()} />
			<Controls />
			<SearchHere />
			<FloatingCard>
				<Panels />
			</FloatingCard>
			<Message />
			{/* The code of a pairing, opened as a page by the camera of a phone: where it is read from. */}
			<Show when={pairScanned()}>
				<Dialog title={say("pair_scanned_title")} onClose={heardScanned} actions={<DialogButton text={say("done")} onClick={heardScanned} />}>
					<p class="body dialog-text">{say("pair_scanned", say("yours"), say("pair_browser"))}</p>
				</Dialog>
			</Show>
		</main>
	);
}

/** Escape goes back, and a slash searches, as on most sites. */
function keys(e: KeyboardEvent): void {
	if (e.defaultPrevented || e.ctrlKey || e.metaKey || e.altKey) return;
	const on = e.target as HTMLElement;
	const typing = on.matches("input, textarea, [contenteditable]");
	if (e.key === "Escape") {
		if (document.querySelector("dialog[open], [popover]:popover-open")) return;
		e.preventDefault();
		escape();
	} else if (e.key === "/" && !typing && !document.querySelector("dialog[open]")) {
		e.preventDefault();
		if (panel().type === "search") document.querySelector<HTMLInputElement>(".panel[data-phase]:not([inert]) .search-input")?.focus();
		else openSearch();
	}
}

function MapSurface() {
	let box!: HTMLDivElement;
	const [trouble, setTrouble] = createSignal<string | null>(null);
	onMount(async () => {
		try {
			const { token, services } = await openMaps();
			if (!token) return setTrouble(say("map_failed", "Mapbox", say("failure_no_key")));
			await map.attach(box, token, services, start);
		} catch (error) {
			console.warn("no map", error);
			const gl = document.createElement("canvas").getContext("webgl2");
			const why = error instanceof ServiceError && (error.failure === "OverAllowance" || error.failure === "OverDay" || error.failure === "RateLimited") ? error.failure : "Offline";
			setTrouble(gl ? say("map_failed", "Mapbox", failureText(why)) : say("map_none"));
		}
	});
	return (
		<div class="map">
			<div class="map-canvas" ref={box} />
			<Show when={trouble()}>{(text) => <p class="map-trouble small">{text()}</p>}</Show>
		</div>
	);
}

/**
 * Two buttons in one capsule: what the map shows, and where one is. Under it, each only when it has something to say: the
 * weather of what the map looks at, the floors of a building, and the compass when north is not up.
 */
function Controls() {
	const turned = () => Math.abs(((map.bearing + 540) % 360) - 180) > 1 || map.pitch > 1;
	const whereAmI = () => {
		if (permission() === "refused") tell(say("allow_refused"));
		else if (permission() !== "given") askPosition();
		if (permission() !== "refused") locate();
	};
	return (
		<div class="controls">
			<div class="capsule">
				<button type="button" class="capsule-button tap" aria-label={say("map")} title={say("map")} onClick={openMapPanel}>
					<Icon of={icons.Layers} size={25} />
				</button>
				<span class="capsule-line" />
				<button type="button" class="capsule-button tap" data-off={map.following === "None" ? "" : undefined} aria-label={say("locate")} title={say("locate")} onClick={whereAmI}>
					<Icon of={map.following === "Heading" ? icons.Compass2 : icons.Locate} size={24} />
				</button>
			</div>
			{/* The weather of what the map looks at; inside a building, its floors take that place. */}
			<Show when={floors().length === 0 && sky()}>{(shown) => <WeatherChip of={shown()} />}</Show>
			{/* The floors of the building looked at, the highest at the top, the one shown on the accent. */}
			<Show when={floors().length > 0}>
				<div class="capsule floors" role="radiogroup" aria-label={say("use_indoor")}>
					<For each={floors()}>
						{([id, name]) => (
							<button
								type="button"
								class="floor tap"
								role="radio"
								aria-checked={floor() === id}
								aria-label={id === "0" && name === "0" ? say("floor_ground") : say("floor", name)}
								onClick={() => chooseFloor(id)}
							>
								<span class="label">{name.slice(0, 4)}</span>
							</button>
						)}
					</For>
				</div>
			</Show>
			<button type="button" class="compass tap" data-shown={turned() ? "" : undefined} tabIndex={turned() ? 0 : -1} aria-hidden={turned() ? undefined : "true"} aria-label={say("north_up")} title={say("north_up")} onClick={() => map.north()}>
				<svg viewBox="-14 -14 28 28" width="28" height="28" aria-hidden="true" style={{ transform: `rotate(${-map.bearing}deg)` }}>
					<path class="compass-north" d="M0-14 4.76 0H-4.76Z" />
					<path class="compass-south" d="M0 14 4.76 0H-4.76Z" />
					<circle class="compass-pin" r="2" />
				</svg>
			</button>
		</div>
	);
}

/** After moving the map during a search: the same question, here. */
function SearchHere() {
	const results = () => (panel().type === "results" && (panel() as ResultsPanel).moved ? (panel() as ResultsPanel) : null);
	return (
		<Show when={results()}>
			{(p) => (
				<div class="search-here">
					<WordButton text={say("search_here")} icon={icons.Search} onClick={() => searchHere(p())} />
				</div>
			)}
		</Show>
	);
}

/** The notice of the service whose map is drawn; Mapbox's is drawn by its own library. */
function Credit(p: { covered: number }) {
	const text = () => (mapAccess() ? credit(settings().base, settings().view) : null);
	return <Show when={text()}>{(words) => <p class="credit" style={{ bottom: card.wide ? `${bars().bottom + 8}px` : `${p.covered + 14}px` }}>{words()}</p>}</Show>;
}

function Message() {
	createEffect(
		on(message, (text) => {
			if (text === null) return;
			const timer = setTimeout(() => tell(null), 4_000);
			onCleanup(() => clearTimeout(timer));
		}),
	);
	return (
		<div class="message-place" role="status" aria-live="polite">
			<Show when={message()}>
				{(text) => (
					<button type="button" class="message label" onClick={() => tell(null)}>
						{text()}
					</button>
				)}
			</Show>
		</div>
	);
}

interface Frame {
	of: Panel;
	back: boolean;
	leaving: () => boolean;
	leave: () => void;
}

/** The panel on top. A new one comes from the side it was asked from, while the one before fades. */
function Panels() {
	const frame = (of: Panel, back: boolean): Frame => {
		const [leaving, setLeaving] = createSignal(false);
		return { of, back, leaving, leave: () => setLeaving(true) };
	};
	const [frames, setFrames] = createSignal<Frame[]>([frame(panel(), false)]);
	createEffect(
		on(
			panel,
			(next) => {
				const now = frames().at(-1)!;
				if (now.of === next) return;
				now.leave();
				setFrames([now, frame(next, !deeper())]);
				setTimeout(() => setFrames((all) => all.filter((f) => !f.leaving())), 100);
			},
			{ defer: true },
		),
	);
	let first = true;
	return (
		<For each={frames()}>
			{(f): JSX.Element => {
				const still = first;
				first = false;
				let box!: HTMLDivElement;
				onMount(() => {
					// The keyboard goes on from the new panel.
					if (!still && !box.contains(document.activeElement)) box.focus({ preventScroll: true });
				});
				return (
					<div class="panel" ref={box} tabIndex={-1} data-phase={f.leaving() ? "out" : still ? "still" : "in"} data-back={f.back ? "" : undefined} data-panel={f.of.type} inert={f.leaving()}>
						{contentOf(f.of)}
					</div>
				);
			}}
		</For>
	);
}

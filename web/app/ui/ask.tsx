import { createEffect, createSignal, For, Match, on, onMount, Show, Switch } from "solid-js";
import * as icons from "../../shared/generated/icons.ts";
import { site } from "../../shared/site.ts";
import { prose } from "../core/ask.ts";
import { duration } from "../core/format.ts";
import { ofMode } from "../generated/kinds.ts";
import { ask, openAsk, restart, retry, stop, topoReady } from "../model/ask.ts";
import { card } from "../model/card.ts";
import { directionsFrom } from "../model/directions.ts";
import { ageOf, openPhone, phone } from "../model/phone.ts";
import { bare, openFound } from "../model/places.ts";
import { openRental } from "../model/rentals.ts";
import { back } from "../model/stack.ts";
import { openStop } from "../model/transit.ts";
import { openWeather } from "../model/weather.ts";
import type { AnswerSaid, AskPanel, Finding, Said, UseSaid } from "../panels.ts";
import { failureText, format, language, say, type Text } from "../words.ts";
import { DiscButton, Forward, Icon, IconDisc, ListRow, Notice, TitleHead, Under } from "./components.tsx";
import { LineRow } from "./lines.tsx";
import { RentalRow } from "./rentals.tsx";
import { FoundRow } from "./search.tsx";
import { listen, listening } from "./speech.ts";
import { SkyRow } from "./weather.tsx";

// Topo, the assistant, in the card (ui/AskUi.kt): what was asked, what it used of the app and what came of it, its
// answer, and the field to ask in. Its rows are the app's own rows, and open the app's own panels.

export const AskHead = (p: { of: AskPanel }) => (
	<TitleHead title={say("ask_name")} under={say("ask_under")} onClose={back}>
		<Show when={p.of.said.length > 0}>
			<DiscButton icon={icons.Edit} label={say("ask_new")} class="ask-new" onClick={() => restart(p.of)} />
		</Show>
	</TitleHead>
);

const TRIES: Text[] = ["ask_try_cafe", "ask_try_home", "ask_try_bike", "ask_try_here", "ask_try_map"];

export function AskBody(p: { of: AskPanel }) {
	let list!: HTMLDivElement;
	const last = () => p.of.said.at(-1);
	const writing = () => {
		const s = last();
		return s?.kind === "answer" ? s.text.length : 0;
	};
	// The person scrolled while Topo wrote: what they read stays where it is.
	let held = false;
	const hold = () => (held = true);
	/** What was just said comes into sight: the end of the conversation, but never past the top of the last of it. */
	const follow = (smooth: boolean) => {
		const body = list.closest<HTMLElement>(".panel-body");
		const items = list.querySelectorAll<HTMLElement>("[data-said]");
		const newest = items[items.length - 1];
		if (!body || !newest) return;
		const top = body.scrollTop + newest.getBoundingClientRect().top - body.getBoundingClientRect().top - 8;
		const to = Math.min(body.scrollHeight - body.clientHeight, top);
		if (to > body.scrollTop + 1) body.scrollTo({ top: to, behavior: smooth && !matchMedia("(prefers-reduced-motion: reduce)").matches ? "smooth" : "instant" });
	};
	createEffect(
		on(
			() => p.of.said.length,
			(n, before) => {
				if (last()?.kind === "question") held = false;
				if (n > (before ?? 0)) requestAnimationFrame(() => follow(true));
			},
			{ defer: true },
		),
	);
	createEffect(on(writing, () => !held && requestAnimationFrame(() => follow(false)), { defer: true }));
	onMount(() => {
		const body = list.closest<HTMLElement>(".panel-body");
		body?.addEventListener("wheel", hold, { passive: true });
		body?.addEventListener("touchmove", hold, { passive: true });
	});
	return (
		<div class="ask" ref={list} role="log" aria-label={say("ask_name")} aria-busy={p.of.busy}>
			<Show when={p.of.said.length === 0}>
				<Welcome of={p.of} />
			</Show>
			<For each={p.of.said}>{(s) => <Saying of={p.of} said={s} />}</For>
			<Show when={p.of.busy && last()?.kind !== "answer"}>
				<div class="ask-thinking" aria-hidden="true">
					<span class="waiting ask-wait-long" />
					<span class="waiting ask-wait-short" />
				</div>
			</Show>
			<Show when={p.of.said.length > 0}>
				<p class="ask-by small soft">{say("ask_by")}</p>
			</Show>
		</div>
	);
}

/** Before anything is asked: what it can do, a few questions to begin with, and what leaves the browser. */
function Welcome(p: { of: AskPanel }) {
	return (
		<div class="ask-hello">
			<p class="body">{say("ask_hello_web")}</p>
			<div class="ask-tries">
				<For each={TRIES}>
					{(t) => (
						<button type="button" class="ask-try label tap" onClick={() => ask(p.of, say(t))}>
							{say(t)}
						</button>
					)}
				</For>
			</div>
			<p class="ask-privacy small soft">{say(site.public ? "ask_privacy_open" : "ask_privacy_web")}</p>
		</div>
	);
}

function Saying(p: { of: AskPanel; said: Said }) {
	const s = p.said;
	switch (s.kind) {
		case "question":
			return (
				<div class="ask-question" data-said>
					<p class="body">{s.text}</p>
				</div>
			);
		case "answer":
			return <Answer of={s} />;
		case "use":
			return <UseRow of={s} />;
		case "problem":
			return (
				<div class="ask-problem" data-said>
					<Notice text={say("ask_failed", failureText(s.failure))} icon={icons.Offline} action={say("retry")} onAction={() => retry(p.of)} />
				</div>
			);
	}
}

/** Topo's words, as text: bold where it says so, lists with their marks. */
function Answer(p: { of: AnswerSaid }) {
	return (
		<div class="ask-answer body" data-said>
			<For each={prose(p.of.text)}>
				{(line) => (
					<Show when={line.parts.length > 0} fallback={<span class="ask-gap" />}>
						<p class="ask-line" data-mark={line.mark ? "" : undefined}>
							<Show when={line.mark}>{(mark) => <span class="ask-mark">{mark()}</span>}</Show>
							<span>
								<For each={line.parts}>{(part) => (part.bold ? <strong>{part.text}</strong> : part.text)}</For>
							</span>
						</p>
					</Show>
				)}
			</For>
		</div>
	);
}

const TOOL_ICONS: Record<string, string> = {
	map_context: icons.Layers,
	show_on_map: icons.Layers,
	where_am_i: icons.Locate,
	my_phone: icons.Phone,
	address: icons.Pin,
	what_is_here: icons.Pin,
	search_places: icons.Search,
	place_details: icons.Search,
	directions: icons.Directions,
	departures: icons.Tram,
	shared_vehicles: icons.Bike,
	traffic: icons.Traffic,
	reach: icons.Timer,
	saved_places: icons.Star,
	weather: icons.SunCloud,
};

/** A tool of the app Topo used: its icon, what it asked, and what came of it; a touch shows the question in full. */
function UseRow(p: { of: UseSaid }) {
	const [open, setOpen] = createSignal(false);
	return (
		<div class="ask-use-group" data-said>
			<button type="button" class="ask-use tap" data-failed={p.of.failure ? "" : undefined} aria-expanded={open()} onClick={() => setOpen(!open())}>
				<Icon of={TOOL_ICONS[p.of.tool] ?? icons.Info} size={18} />
				<span class="ask-use-label label clip-2">{p.of.label}</span>
				<span class="ask-use-told">
					<Switch>
						<Match when={!p.of.done}>
							<span class="waiting ask-wait-told" />
						</Match>
						<Match when={p.of.failure}>{(f) => <span class="small clip ask-failed">{failureText(f())}</span>}</Match>
						<Match when={p.of.told}>{(told) => <span class="small soft clip">{told()}</span>}</Match>
					</Switch>
				</span>
			</button>
			<Show when={open() && p.of.asked !== ""}>
				<p class="ask-asked small soft">{p.of.asked}</p>
			</Show>
			<Show when={p.of.shown}>{(f) => <Found of={f()} />}</Show>
		</div>
	);
}

/** What a tool found, as the app shows it everywhere else: a touch opens it in its own panel. */
function Found(p: { of: Finding }) {
	const f = p.of;
	switch (f.kind) {
		case "places":
			return <For each={f.list.slice(0, 5)}>{(x) => <FoundRow of={x} onClick={() => openFound(x)} />}</For>;
		case "routes":
			return (
				<For each={f.list.slice(0, 3)}>
					{(r, i) => (
						<ListRow
							title={duration(r.durationS, language() === "fr")}
							under={<Under>{[String(format().distance(r.distanceM)), r.summary || null].filter(Boolean).join(" · ")}</Under>}
							lead={<IconDisc icon={ofMode[f.mode]} look={i() === 0 ? "action" : "quiet"} />}
							trailing={<Forward />}
							onClick={() => {
								if (f.from.position && f.to.position) directionsFrom(f.from.position, f.from.name, bare(f.to.name ?? say("destination"), f.to.position, "Place").best, f.mode);
							}}
						/>
					)}
				</For>
			);
		case "lines":
			return <For each={f.board.lines.slice(0, 4)}>{(l) => <LineRow of={l} onClick={() => openStop(f.board.stop, f.board.position, f.board.stopId, l.kind ?? "Bus")} />}</For>;
		case "rentals":
			return <For each={f.list.slice(0, 4)}>{(r) => <RentalRow of={r} onClick={() => openRental(r, Date.now())} />}</For>;
		case "sky":
			return <SkyRow of={f.glance} onClick={() => openWeather(f.at)} />;
		case "phone":
			return (
				<Show when={phone()}>
					{(own) => <ListRow title={own().name} under={<Under>{ageOf(own())}</Under>} lead={<IconDisc icon={icons.Phone} />} trailing={<Forward />} onClick={openPhone} />}
				</Show>
			);
	}
}

/** Where to ask: a field as the search's, the voice, and the disc that sends, in the accent; a square while Topo writes. */
export function PromptBar(p: { of: AskPanel }) {
	let field!: HTMLInputElement;
	onMount(() => {
		if (p.of.said.length === 0) field.focus({ preventScroll: true });
	});
	const send = () => {
		if (p.of.text.trim() === "") return;
		// On a phone the keyboard goes, so that the map shows what is found.
		if (!card.wide) field.blur();
		ask(p.of, p.of.text);
	};
	return (
		<form
			class="ask-prompt"
			onSubmit={(e) => {
				e.preventDefault();
				send();
			}}
		>
			<div class="ask-field">
				<input
					ref={field}
					class="ask-input row"
					type="text"
					enterkeyhint="send"
					autocomplete="off"
					autocapitalize="sentences"
					value={p.of.text}
					placeholder={say("ask_hint")}
					aria-label={say("ask_hint")}
					onInput={(e) => (p.of.text = e.currentTarget.value)}
					// Reached with the card folded: it opens, so that what is written can be seen.
					onFocus={() => card.target === "Peek" && card.settle(card.wide ? "Full" : "Half")}
				/>
				<Show when={listen && p.of.text === "" && !p.of.busy ? listen : null}>
					{(start) => (
						<span class="speak" data-on={listening() ? "" : undefined}>
							<DiscButton icon={icons.Mic} label={say("speak")} look="plain" size={42} onClick={() => start()((text) => ask(p.of, text))} />
						</span>
					)}
				</Show>
			</div>
			<Show
				when={p.of.busy}
				fallback={<DiscButton icon={icons.Send} label={say("ask_send")} look={p.of.text.trim() === "" ? "soft" : "action"} size={42} class="ask-send" onClick={send} />}
			>
				<DiscButton icon={icons.Stop} label={say("ask_stop")} size={42} class="ask-stop" onClick={() => stop(p.of)} />
			</Show>
		</form>
	);
}

/**
 * Topo, where one already is (AskUi.kt, TopoAsk): a quiet row of two or three questions about what the panel shows, after
 * what matters most in it. A touch asks Topo, which reads the panel underneath. Nothing without a key for xAI.
 */
export function TopoAsk(p: { questions: string[]; class?: string }) {
	return (
		<Show when={topoReady() && p.questions.length > 0}>
			<div class={`topo-ask ${p.class ?? ""}`} role="group" aria-label={say("ask_entry")}>
				<Icon of={icons.Chat} size={20} class="topo-ask-mark" />
				<For each={p.questions}>
					{(q) => (
						<button type="button" class="ask-try label tap" onClick={() => openAsk(q)}>
							{q}
						</button>
					)}
				</For>
			</div>
		</Show>
	);
}

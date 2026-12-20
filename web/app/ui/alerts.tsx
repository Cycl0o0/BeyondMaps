import { createSignal, For, Show } from "solid-js";
import * as icons from "../../shared/generated/icons.ts";
import type { Alert, Concern, Told } from "../core/alerts.ts";
import { hm } from "../core/format.ts";
import { back } from "../model/stack.ts";
import type { AlertsPanel } from "../panels.ts";
import { capital, locale, say } from "../words.ts";
import { away, DiscButton, Heading, Icon, LineBadge, Rule } from "./components.tsx";

/** What the networks say of their lines (ui/AlertsUi.kt). */

/** The messages that change the ride, now. */
export const here = (told: Told[]): Told[] => told.filter((t) => t.concern === "Here");

/** In one line: the first message in its network's words, and how many more there are. */
export function AlertLine(p: { of: Told[]; onClick?: () => void; class?: string }) {
	const inner = () => (
		<>
			<Icon of={icons.WarningFill} size={17} label={say("alerts_mark")} />
			<span class="label clip-2 alert-title">{p.of[0]!.alert.title}</span>
			<Show when={p.of.length > 1}>
				<span class="label">+{p.of.length - 1}</span>
			</Show>
			<Show when={p.onClick}>
				<Icon of={icons.Forward} size={13} />
			</Show>
		</>
	);
	return (
		<Show when={p.of.length > 0}>
			<Show when={p.onClick} fallback={<span class={`alert-line ${p.class ?? ""}`}>{inner()}</span>}>
				<button
					type="button"
					class={`alert-line tap ${p.class ?? ""}`}
					onClick={(e) => {
						e.stopPropagation();
						p.onClick!();
					}}
				>
					{inner()}
				</button>
			</Show>
		</Show>
	);
}

export const AlertsHead = (p: { of: AlertsPanel }) => (
	<header class="run-head">
		<LineBadge line={p.of.line} kind={p.of.kind} color={p.of.color} textColor={p.of.textColor} />
		<h1 class="title clip run-title">{say("alerts")}</h1>
		<DiscButton icon={icons.Close} label={say("close")} onClick={back} />
	</header>
);

/** Those that change the ride in full, then the others, folded to their titles. */
export function AlertsBody(p: { of: AlertsPanel }) {
	const parts: [Concern, string | null][] = [
		["Here", null],
		["Later", "alerts_later"],
		["Aside", "alerts_aside"],
	];
	return (
		<>
			<For each={parts}>
				{([concern, head]) => {
					const some = () => p.of.told.filter((t) => t.concern === concern);
					return (
						<Show when={some().length > 0}>
							<Show when={head}>{(h) => <Heading text={say(h() as "alerts_later")} class={some().length === p.of.told.length ? "" : "heading-after"} />}</Show>
							<For each={some()}>
								{(t, i) => (
									<>
										<Show when={i() > 0}>
											<Rule />
										</Show>
										<Message of={t.alert} open={concern === "Here"} />
									</>
								)}
							</For>
						</Show>
					);
				}}
			</For>
			<p class="trip-by small soft">{say("alerts_by")}</p>
		</>
	);
}

function Message(p: { of: Alert; open: boolean }) {
	const [whole, setWhole] = createSignal(p.open);
	const folds = () => !p.open && (p.of.text !== "" || p.of.url !== null);
	const when = () => period(p.of);
	return (
		<div class="alert" data-open={p.open ? "" : undefined}>
			<button type="button" class="alert-head tap" disabled={!folds()} aria-expanded={folds() ? whole() : undefined} onClick={() => setWhole(!whole())}>
				<span class={p.open ? "strong" : "row"}>{p.of.title}</span>
				<Show when={folds()}>
					<Icon of={whole() ? icons.Up : icons.Down} size={14} class="soft" />
				</Show>
			</button>
			<Show when={when()}>{(w) => <span class="small alert-when">{w()}</span>}</Show>
			<Show when={whole()}>
				<Show when={p.of.text}>
					<p class="body alert-text">{p.of.text}</p>
				</Show>
				<Show when={p.of.url}>
					{(url) => (
						<a class="word-button tap alert-site" href={url()} {...away(url())}>
							<Icon of={icons.Open} size={19} />
							<span class="word-text">{say("alerts_site")}</span>
						</a>
					)}
				</Show>
			</Show>
		</div>
	);
}

/** When it holds: `Jusqu’au 4 juillet`, `Du 19 au 21 décembre`. Null when the network does not say. */
function period(a: Alert): string | null {
	const now = Date.now();
	const next = a.periods.filter((p) => p.to === null || p.to > now).sort((x, y) => (x.from ?? 0) - (y.from ?? 0))[0];
	if (!next) return null;
	const from = next.from !== null && next.from > now ? next.from : null;
	// Beyond a few years it has no end.
	const to = next.to !== null && next.to < now + 1_000 * 86_400_000 ? next.to : null;
	const today = new Date().toDateString();
	const day = (at: number) => {
		const d = new Date(at);
		const near = Math.abs(d.getTime() - now) < 2 * 86_400_000 && (d.toDateString() === today || d.getTime() > now);
		const words = new Intl.DateTimeFormat(locale(), { day: "numeric", month: "long", ...(d.getFullYear() === new Date().getFullYear() ? {} : { year: "numeric" }) }).format(d);
		return near ? `${words}, ${hm(at)}` : words;
	};
	if (from !== null && to !== null) return day(from) === day(to) ? day(from) : say("from_to", day(from), day(to));
	if (from !== null) return say("from_date", day(from));
	if (to !== null && new Date(to).toDateString() === today) return capital(say("until", hm(to)));
	if (to !== null) return say("until_date", day(to));
	return null;
}

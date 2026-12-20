import { createMemo, createSignal, For, Match, onMount, Show, Switch } from "solid-js";
import * as icons from "../../shared/generated/icons.ts";
import { CATEGORIES, entries, type Found, isAddress, keysOf, type Service, serviceLabel, townOf, whereOf } from "../core/place.ts";
import { likeQuestion } from "../core/ask.ts";
import { folded } from "../core/text.ts";
import type { Reply } from "../data/repository.ts";
import { ofKind } from "../generated/kinds.ts";
import { openAsk, topoReady } from "../model/ask.ts";
import { setStop } from "../model/directions.ts";
import { bare, openFound } from "../model/places.ts";
import { categoriesLike, chooseSuggestion, openCategory, searchHere, submit, type as typeIn, visible } from "../model/search.ts";
import { back } from "../model/stack.ts";
import { HERE, type ResultsPanel, type SearchPanel } from "../panels.ts";
import { distanceTo } from "../state/position.ts";
import { saved } from "../state/places.ts";
import { clearRecents, recents } from "../state/recents.ts";
import { capital, categoryName, failureText, format, say } from "../words.ts";
import { Choice, DiscButton, Stripes, Heading, Icon, IconDisc, ListRow, Notice, RoleDisc, TitleHead, Under, WaitingRows } from "./components.tsx";
import { RecentRow, Speak } from "./home.tsx";
import { HoursLine } from "./hours.tsx";

// ----- searching (ui/HomeUi.kt, "Search") -----

const LIST = "suggestions";

export function SearchHead(p: { of: SearchPanel }) {
	let field!: HTMLInputElement;
	onMount(() => field.focus({ preventScroll: true }));
	const hint = () => {
		const { purpose } = p.of;
		if (purpose.for === "find") return say("search_hint");
		if (purpose.for === "keep") return say(purpose.role === "Home" ? "where_home" : "where_work");
		return say(purpose.index === 0 ? "where_from" : purpose.index === purpose.directions.stops.length - 1 ? "where_to" : "where_stop");
	};
	return (
		<form
			class="search-head"
			role="search"
			onSubmit={(e) => {
				e.preventDefault();
				submit(p.of.text, p.of.purpose);
			}}
		>
			<div class="search-pill search-typing">
				<Icon of={icons.Search} size={21} class="soft" />
				<input
					ref={field}
					class="search-input row"
					type="text"
					enterkeyhint="search"
					autocomplete="off"
					spellcheck={false}
					value={p.of.text}
					placeholder={hint()}
					aria-label={hint()}
					role="combobox"
					aria-expanded={p.of.text.trim().length >= 2}
					aria-controls={LIST}
					aria-autocomplete="list"
					onInput={(e) => typeIn(p.of, e.currentTarget.value)}
					onKeyDown={(e) => walk(e, field)}
				/>
				<Show when={p.of.text !== ""} fallback={<Speak purpose={p.of.purpose} />}>
					<DiscButton
						icon={icons.Close}
						label={say("clear")}
						look="line"
						size={24}
						onClick={() => {
							typeIn(p.of, "");
							field.focus();
						}}
					/>
				</Show>
			</div>
			<button type="button" class="search-cancel tap" onClick={back}>
				{say("cancel")}
			</button>
		</form>
	);
}

/** Up and down in what is suggested, while the text stays under the fingers; Enter takes the line reached. */
function walk(e: KeyboardEvent, field: HTMLInputElement): void {
	const list = document.getElementById(LIST);
	if (!list) return;
	const all = [...list.querySelectorAll<HTMLElement>(".list-row")];
	const at = all.findIndex((row) => row.hasAttribute("data-active"));
	const go = (to: number) => {
		e.preventDefault();
		all[at]?.removeAttribute("data-active");
		const row = all[to];
		if (!row) return field.removeAttribute("aria-activedescendant");
		row.id = `${LIST}-${to}`;
		row.setAttribute("data-active", "");
		row.scrollIntoView({ block: "nearest" });
		field.setAttribute("aria-activedescendant", row.id);
	};
	if (e.key === "ArrowDown") go(at + 1 >= all.length ? -1 : at + 1);
	else if (e.key === "ArrowUp") go(at < 0 ? all.length - 1 : at - 1);
	else if (e.key === "Enter" && at >= 0) {
		e.preventDefault();
		all[at]!.click();
	} else if (e.key === "Escape" && at >= 0) {
		e.stopPropagation();
		go(-1);
	}
}

export function SearchBody(p: { of: SearchPanel }) {
	const [all, setAll] = createSignal(false);
	const typed = () => p.of.text.trim();
	const purpose = () => p.of.purpose;
	// A question goes to Topo first; any other text may still be asked of it, at the end.
	const topo = () => purpose().for === "find" && topoReady();
	const question = () => topo() && likeQuestion(typed());
	const AskRow = (q: { quiet?: boolean }) => (
		<ListRow title={say("ask_entry")} under={<Under>{`« ${typed()} »`}</Under>} lead={<IconDisc icon={icons.Chat} look={q.quiet ? "quiet" : "action"} />} onClick={() => openAsk(typed())} />
	);
	const mine = createMemo(() => {
		const q = folded(typed());
		return q.length < 2 ? [] : saved().filter((s) => folded(s.name).startsWith(q) || folded(s.name).split(" ").some((w) => w.startsWith(q))).slice(0, 3);
	});
	return (
		<div id={LIST}>
			<Show when={purpose().for === "stop"}>
				<ListRow
					title={say("my_position")}
					lead={<IconDisc icon={icons.Locate} />}
					onClick={() => {
						const to = purpose();
						if (to.for !== "stop") return;
						back();
						setStop(to.directions, to.index, HERE);
					}}
				/>
			</Show>
			<Show
				when={typed().length >= 2}
				fallback={
					<>
						<Show when={topo()}>
							<ListRow title={say("ask_entry")} under={<Under>{say("ask_entry_about_web")}</Under>} lead={<IconDisc icon={icons.Chat} />} onClick={() => openAsk()} />
						</Show>
						<Show when={purpose().for === "find"}>
							<Heading text={say("nearby")} class="search-nearby">
								<button type="button" class="head-word label tap" aria-expanded={all()} onClick={() => setAll(!all())}>
									{say(all() ? "less" : "more")}
								</button>
							</Heading>
							<div class="categories">
								<For each={CATEGORIES.slice(0, all() ? 16 : 8)}>
									{(c) => (
										<button type="button" class="category tap" onClick={() => openCategory(c)}>
											<IconDisc icon={ofKind[c.kind]} look="quiet" size={54} />
											<span class="small clip">{categoryName(c)}</span>
										</button>
									)}
								</For>
							</div>
						</Show>
						<Show when={recents().length > 0}>
							<Heading text={say("recents")} class="search-recents">
								<button type="button" class="head-word label tap" onClick={clearRecents}>
									{say("clear")}
								</button>
							</Heading>
							<For each={recents()}>{(r) => <RecentRow of={r} purpose={purpose()} />}</For>
						</Show>
					</>
				}
			>
				<Show when={question()}>
					<AskRow />
				</Show>
				<For each={mine()}>
					{(s) => <ListRow title={s.name} under={<Show when={s.where}>{(where) => <Under>{where()}</Under>}</Show>} lead={<RoleDisc role={s.role} kind={s.kind} />} onClick={() => openFound(bare(s.name, s.position, s.kind, s.where), purpose())} />}
				</For>
				<Show when={purpose().for === "find"}>
					<For each={categoriesLike(typed())}>{(c) => <ListRow title={categoryName(c)} under={<Under>{say("nearby")}</Under>} lead={<IconDisc icon={ofKind[c.kind]} look="quiet" />} onClick={() => openCategory(c, purpose())} />}</For>
				</Show>
				<Show when={p.of.suggestions.length === 0 && p.of.busy}>
					<WaitingRows count={4} />
				</Show>
				<For each={p.of.suggestions}>
					{(s) =>
						s.type === "place" ? (
							<FoundRow of={s.found} onClick={() => chooseSuggestion(s, purpose())} />
						) : (
							<ListRow title={s.title} under={<Under>{say("search_for")}</Under>} lead={<IconDisc icon={icons.Search} look="quiet" />} onClick={() => chooseSuggestion(s, purpose())} />
						)
					}
				</For>
				<Show when={p.of.failure}>{(f) => <Notice class="notice-first" text={failureText(f())} icon={icons.Offline} />}</Show>
				<Show when={!p.of.busy}>
					<ListRow title={say("search_all", typed())} lead={<IconDisc icon={icons.Search} />} onClick={() => submit(typed(), purpose())} />
				</Show>
				<Show when={topo() && !question()}>
					<AskRow quiet />
				</Show>
			</Show>
		</div>
	);
}

// ----- results (ui/PlaceUi.kt, "Results") -----

export const ResultsHead = (p: { of: ResultsPanel }) => (
	<>
		<TitleHead title={"text" in p.of.query ? p.of.query.text : categoryName(p.of.query.category)} onClose={back} />
		<div class="choices results-choices">
			<Choice text={say("open_now")} on={p.of.openNow} icon={icons.Clock} onClick={() => (p.of.openNow = !p.of.openNow)} />
		</div>
	</>
);

export function ResultsBody(p: { of: ResultsPanel }) {
	const shown = createMemo(() => visible(p.of));
	const hidden = () => p.of.openNow && (p.of.result?.places.length ?? 0) > 0;
	return (
		<Show when={p.of.result} fallback={<WaitingRows count={6} />}>
			{(result) => (
				<>
					<Show when={shown().length === 0}>
						<Switch
							fallback={<Notice class="notice-first" text={say(hidden() ? "none_open" : "nothing_found")} icon={icons.Search} action={hidden() ? say("show_all") : null} onAction={() => (p.of.openNow = false)} />}
						>
							<Match when={result().waiting}>
								<WaitingRows count={4} />
							</Match>
							<Match when={result().failure}>{(f) => <Notice class="notice-first" text={failureText(f())} icon={icons.Offline} action={say("retry")} onAction={() => searchHere(p.of)} />}</Match>
						</Switch>
					</Show>
					<For each={shown()}>{(f) => <FoundRow of={f} marked onClick={() => openFound(f, p.of.purpose)} />}</For>
					<Show when={shown().length > 0 && !result().waiting}>
						<Asked replies={result().replies} />
					</Show>
				</>
			)}
		</Show>
	);
}

/** Which services answered a search, and which did not. */
function Asked(p: { replies: Partial<Record<Service, Reply>> }) {
	const gave = () => entries(p.replies).flatMap(([s, r]) => ("gave" in r ? [s] : []));
	const failed = () => entries(p.replies).flatMap(([s, r]) => ("failed" in r ? [`${serviceLabel[s]} : ${failureText(r.failed)}`] : []));
	return (
		<div class="asked">
			<Stripes agree={gave()} silent />
			<p class="small soft">{[say("answered_by", gave().map((s) => serviceLabel[s]).join(", ")), ...failed()].join("\n")}</p>
		</div>
	);
}

/** A found place in a list: what it is, how far, whether it is open, and who knows it. */
export function FoundRow(p: { of: Found; marked?: boolean; onClick: () => void }) {
	const place = () => p.of.best;
	const about = () => {
		const { kind, name, address, category, fullAddress } = place();
		const away = distanceTo(place().position);
		const what = kind === "Area" ? (fullAddress?.startsWith(`${name}, `) ? fullAddress.slice(name.length + 2) : fullAddress) : isAddress(kind) ? townOf(address) : (category ?? whereOf(place()));
		return [away === null ? null : String(format().distance(away)), what ? capital(what) : null].filter(Boolean).join(" · ");
	};
	return (
		<ListRow
			title={place().name}
			lead={<IconDisc icon={ofKind[place().kind]} look={isAddress(place().kind) ? "quiet" : "action"} />}
			under={
				<>
					<Under>{about()}</Under>
					<Show when={place().hours}>{(h) => <HoursLine hours={h()} class="small" />}</Show>
				</>
			}
			trailing={
				<Show when={p.marked && keysOf(p.of.by).length > 0}>
					<Stripes agree={keysOf(p.of.by)} />
				</Show>
			}
			onClick={p.onClick}
		/>
	);
}

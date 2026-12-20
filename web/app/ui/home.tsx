import { For, Match, Show, Switch } from "solid-js";
import * as icons from "../../shared/generated/icons.ts";
import { isAddress } from "../core/place.ts";
import { ofKind } from "../generated/kinds.ts";
import { isLive, openPhone, phone, ageOf } from "../model/phone.ts";
import { openRecent, openSaved } from "../model/places.ts";
import { openSearch, submit } from "../model/search.ts";
import { openStop } from "../model/transit.ts";
import { openSavedList, openSettings } from "../model/yours.ts";
import { FIND, type HomePanel, type Purpose } from "../panels.ts";
import { askPosition, distanceTo, permission } from "../state/position.ts";
import { saved, type SavedPlace } from "../state/places.ts";
import { type Recent, recents, removeRecent } from "../state/recents.ts";
import { failureText, format, say } from "../words.ts";
import { age, duration } from "./clock.ts";
import { now } from "./clock.ts";
import { DiscButton, type DiscLook, Forward, Heading, Icon, IconDisc, ListRow, MeDisc, Notice, roleIcon, roleLook, Rule, Under, WaitingRows } from "./components.tsx";
import { LineRow } from "./lines.tsx";
import { RentalsNearby } from "./rentals.tsx";
import { listening, listen } from "./speech.ts";

/** The first row of the card at rest: where to ask, and the way to one's own things (ui/HomeUi.kt). */
export const HomeHead = () => (
	<div class="home-head">
		<div class="search-pill">
			<button type="button" class="search-open tap" onClick={() => openSearch()} aria-keyshortcuts="/">
				<Icon of={icons.Search} size={21} />
				<span class="row search-hint">{say("search_hint")}</span>
			</button>
			<Speak purpose={FIND} />
		</div>
		<button type="button" class="me tap" aria-label={say("yours")} title={say("yours")} onClick={openSettings}>
			<MeDisc />
		</button>
	</div>
);

/** Asking aloud, where the browser can listen. */
export const Speak = (p: { purpose: Purpose }) => (
	<Show when={listen}>
		{(start) => (
			<span class="speak" data-on={listening() ? "" : undefined}>
				<DiscButton icon={icons.Mic} label={say("speak")} look="plain" size={42} onClick={() => start()((text) => submit(text, p.purpose))} />
			</span>
		)}
	</Show>
);

export function HomeBody(p: { of: HomePanel }) {
	return (
		<>
			<PhoneRow />
			<Heading text={say("favorites")} class="home-favorites" onClick={openSavedList} />
			<Favorites of={p.of} />
			<Switch
				fallback={
					<>
						<NearbyBoard of={p.of} />
						<RentalsNearby of={p.of} />
					</>
				}
			>
				<Match when={permission() === "ask"}>
					<Notice class="home-notice" text={say("allow_location")} icon={icons.Target} action={say("allow")} onAction={askPosition} />
				</Match>
				<Match when={permission() === "refused"}>
					<Notice class="home-notice" text={say("allow_refused")} icon={icons.Target} />
				</Match>
			</Switch>
			<Show when={recents().length > 0}>
				<Heading text={say("recents")} class="home-recents" />
				<For each={recents().slice(0, 6)}>{(r) => <RecentRow of={r} purpose={FIND} />}</For>
			</Show>
		</>
	);
}

/** Said at the top of the card while the person's phone shows itself here. */
function PhoneRow() {
	const shown = () => {
		const p = phone();
		return p?.last ? p : null;
	};
	return (
		<Show when={shown()}>
			{(p) => (
				<button type="button" class="phone-row tap" onClick={openPhone}>
					<IconDisc icon={icons.Live} look={isLive(p()) ? "kept" : "soft"} size={38} />
					<span class="list-words">
						<span class="row clip">{say("phone_live")}</span>
						<Under>{[p().last!.payload.addr?.split(", ")[0], ageOf(p())].filter(Boolean).join(" · ")}</Under>
					</span>
					<Forward />
				</button>
			)}
		</Show>
	);
}

function Favorites(p: { of: HomePanel }) {
	const of = (role: SavedPlace["role"]) => saved().find((s) => s.role === role);
	const under = (s: SavedPlace) => {
		const seconds = p.of.times[s.id];
		return seconds === undefined ? null : seconds === 0 ? say("you_are_here") : duration(seconds);
	};
	const own = (role: "Home" | "Work", name: "home" | "work") => (
		<Show when={of(role)} fallback={<Favorite icon={roleIcon(role, "Place")} name={say(name)} under={say("add")} look="quiet" onClick={() => openSearch({ for: "keep", role })} />}>
			{(s) => <Favorite icon={roleIcon(role, "Place")} name={say(name)} under={under(s())} look={roleLook[role]} onClick={() => openSaved(s())} />}
		</Show>
	);
	const others = () => saved().filter((s) => s.role === "Favorite").sort((a, b) => b.created - a.created).slice(0, 12);
	return (
		<div class="favorites">
			{own("Home", "home")}
			{own("Work", "work")}
			<Show when={of("Parked")}>{(s) => <Favorite icon={icons.Parking} name={say("parked")} under={under(s()) ?? s().where?.split(",")[0] ?? null} look="kept" onClick={() => openSaved(s())} />}</Show>
			<For each={others()}>{(s) => <Favorite icon={s.kind === "Place" || isAddress(s.kind) ? icons.Star : ofKind[s.kind]} name={s.name} under={under(s)} look="kept" onClick={() => openSaved(s)} />}</For>
			<Favorite icon={icons.Plus} name={say("new_favorite")} under={null} look="quiet" onClick={() => openSearch()} />
		</div>
	);
}

const Favorite = (p: { icon: string; name: string; under: string | null; look: DiscLook; onClick: () => void }) => (
	<button type="button" class="favorite tap" onClick={() => p.onClick()}>
		<IconDisc icon={p.icon} look={p.look} size={62} />
		<span class="label clip">{p.name}</span>
		<span class="small soft clip">{p.under ?? "\u00a0"}</span>
	</button>
);

/** The next departures of the nearest stop. */
function NearbyBoard(p: { of: HomePanel }) {
	const board = () => (p.of.board?.state === "ready" ? p.of.board.value : null);
	/** The lines that leave first. */
	const soon = () => {
		const time = now();
		const first = (l: NonNullable<ReturnType<typeof board>>["lines"][number]) => l.next.find((d) => d.time >= time)?.time;
		return (board()?.lines ?? [])
			.filter((l) => first(l) !== undefined)
			.sort((a, b) => first(a)! - first(b)!)
			.slice(0, 4);
	};
	const told = (at: NonNullable<ReturnType<typeof board>>) => {
		const away = distanceTo(at.position);
		return [away === null ? null : String(format().distance(away)), p.of.asked === null ? null : age(p.of.asked)].filter(Boolean).join(" · ");
	};
	return (
		<Switch>
			<Match when={p.of.board?.state === "busy"}>
				<div class="board-waiting">
					<span class="waiting board-name" />
					<WaitingRows count={3} />
				</div>
			</Match>
			<Match when={p.of.board?.state === "failed" && p.of.board}>{(b) => <Notice class="home-notice" text={say("departures_failed", failureText(b().failure))} icon={icons.Tram} />}</Match>
			<Match when={board()}>
				{(b) => {
					const open = (kind = b().lines[0]?.kind ?? null) => openStop(b().stop, b().position, b().stopId, kind ?? "Bus");
					return (
						<div class="board">
							<Heading text={b().stop} onClick={() => open()}>
								<span class="small soft">{told(b())}</span>
							</Heading>
							<For each={soon()}>
								{(l, i) => (
									<>
										<Show when={i() > 0}>
											<Rule from={70} />
										</Show>
										<LineRow of={l} onClick={() => open(l.kind)} />
									</>
								)}
							</For>
						</div>
					);
				}}
			</Match>
		</Switch>
	);
}

/** Something looked for lately. A long press takes it away, as on the phone; a mouse finds a cross. */
export const RecentRow = (p: { of: Recent; purpose: Purpose }) => (
	<div class="recent">
		<ListRow
			title={p.of.text}
			under={<Show when={p.of.where}>{(where) => <Under>{where()}</Under>}</Show>}
			lead={<IconDisc icon={p.of.kind ? ofKind[p.of.kind] : icons.Search} look="quiet" />}
			onClick={() => openRecent(p.of, p.purpose)}
			onContextMenu={(e) => {
				e.preventDefault();
				removeRecent(p.of);
			}}
			beside={<DiscButton class="recent-away" icon={icons.Close} label={say("forget")} look="plain" size={28} onClick={() => removeRecent(p.of)} />}
		/>
	</div>
);

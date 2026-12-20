import { createMemo, createSignal, For, type JSX, Match, Show, Switch } from "solid-js";
import * as icons from "../../shared/generated/icons.ts";
import { type Facts, factsOf, host, spread, type Verdict } from "../core/agreement.ts";
import { neverCloses, type OpeningHours, ranges, weekday } from "../core/hours.ts";
import { decimal } from "../core/latlon.ts";
import { areaOf, type By, entries, isAddress, keysOf, SERVICES, type Service, serviceLabel, townOf, whereOf } from "../core/place.ts";
import { ofMode } from "../generated/kinds.ts";
import { directionsTo } from "../model/directions.ts";
import { copy } from "../model/links.ts";
import { sendPlace } from "../model/pairing.ts";
import { sharePlace } from "../model/spots.ts";
import { dropPin, homely, openSources, toggleSaved } from "../model/places.ts";
import { back } from "../model/stack.ts";
import { opinionsOf, type PlacePanel, ratingOf, type SourcesPanel } from "../panels.ts";
import { linked } from "../state/pairing.ts";
import { savedAt } from "../state/places.ts";
import { distanceTo } from "../state/position.ts";
import { settings } from "../state/settings.ts";
import { capital, dayName, failureText, format, homeCountry, say } from "../words.ts";
import { CrowdChart } from "./charts.tsx";
import { duration } from "./clock.ts";
import { ActionButton, type Cell, Cells, DiscButton, Stripes, Group, Heading, Icon, Notice, Row, Rule, TitleHead, WaitingRows } from "./components.tsx";
import { HoursLine, statusWords } from "./hours.tsx";
import { dialled, web } from "./numbers.ts";
import { AddressFacts, AroundFacts, CoordinateFacts } from "./point.tsx";
import { ReviewsBlock } from "./reviews.tsx";
import { PointTools } from "./tools.tsx";
import { TopoAsk } from "./ask.tsx";

/** A place: what it is, when it opens, what is thought of it, and who says so (ui/PlaceUi.kt). */

const isPoint = (p: PlacePanel) => p.pinned || isAddress(p.found.best.kind);

export function PlaceHead(p: { of: PlacePanel }) {
	const place = () => p.of.found.best;
	const under = () =>
		isPoint(p.of) ? (townOf(place().address) ?? place().fullAddress ?? null) : [place().category ? capital(place().category!) : null, areaOf(place().address)].filter(Boolean).join(" · ") || null;
	return (
		<TitleHead title={place().name} under={under()} onClose={back}>
			<Show when={linked()}>
				<DiscButton icon={icons.Device} label={say("send_to_phone")} onClick={() => void sendPlace(p.of.found)} />
			</Show>
			<DiscButton icon={icons.Share} label={say("share")} onClick={() => void sharePlace(p.of.found)} />
		</TitleHead>
	);
}

export function PlaceBody(p: { of: PlacePanel }) {
	let reviews: HTMLElement | undefined;
	const place = () => p.of.found.best;
	const facts = createMemo<Facts | null>(() => (keysOf(p.of.found.by).length === 0 ? null : factsOf(p.of.found.by)));
	const gone = () => p.of.extras?.closedForGood === true || opinionsOf(p.of).some((o) => o.closed);
	const photos = createMemo(() => (p.of.extras?.photos.length ? p.of.extras.photos : opinionsOf(p.of).flatMap((o) => o.photos)));
	const kept = () => savedAt(place().position);
	const eta = () => p.of.eta;
	const busy = () => p.of.extras?.busy[weekday(new Date())];
	return (
		<>
			<div class="actions" data-wide-first="">
				<ActionButton
					icon={ofMode[eta()?.mode ?? settings().mode]}
					label={eta() ? duration(eta()!.seconds) : say("directions")}
					primary
					described={eta() ? `${say("directions")}, ${duration(eta()!.seconds)}` : undefined}
					onClick={() => directionsTo(place(), eta()?.mode === "Walk" ? "Walk" : settings().mode)}
				/>
				<Show when={place().phone}>{(phone) => <ActionButton icon={icons.Phone} label={say("call")} href={`tel:${phone().replace(/[^\d+]/g, "")}`} />}</Show>
				<Show when={place().website}>{(site) => <ActionButton icon={icons.Globe} label={say("website")} href={web(site())} />}</Show>
				<ActionButton icon={kept() ? icons.Star : icons.Plus} label={say(kept() ? "saved" : "save")} onClick={() => toggleSaved(p.of)} />
			</div>
			<Show when={gone()}>
				<Notice class="place-gone" text={say("closed_for_good")} icon={icons.Warning} />
			</Show>
			<Glance of={p.of} facts={facts()} onReviews={() => reviews?.scrollIntoView({ block: "start", behavior: "smooth" })} />
			<Photos urls={photos()} />
			<Show when={facts()?.hours}>{(v) => <Hours of={v()} />}</Show>
			<TopoAsk questions={isPoint(p.of) ? [say("ask_q_point", place().name), say("ask_q_way", place().name)] : [say(facts()?.hours ? "ask_q_similar" : "ask_q_hours", place().name), say("ask_q_way", place().name), say("ask_q_around", place().name)]} />
			<Show when={isPoint(p.of)} fallback={<Details of={p.of} facts={facts()} />}>
				<PointTools at={place().position} name={place().name} />
				<Show when={facts()} fallback={<Show when={p.of.checking}><div class="place-waiting"><WaitingRows count={2} /></div></Show>}>
					<AddressFacts found={p.of.found} point={place().position} />
					<Compare of={p.of} />
				</Show>
				<AroundFacts info={p.of.info} />
				<CoordinateFacts point={place().position} />
			</Show>
			<Show when={Object.keys(p.of.opinions).length > 0}>
				<section ref={reviews}>
					<ReviewsBlock of={p.of} />
				</section>
			</Show>
			<Show when={busy()}>
				{(hours) => (
					<div class="crowds">
						<h2 class="heading">{say("crowds")}</h2>
						<CrowdChart hours={hours()} now={new Date().getHours()} />
					</div>
				)}
			</Show>
			<Attributes of={p.of.extras?.attributes ?? []} />
			<Show when={!p.of.checking && !facts() && p.of.failure}>{(f) => <Notice class="place-failed" text={failureText(f())} icon={icons.Offline} />}</Show>
		</>
	);
}

/** The facts read at a glance, side by side: hours, rating, price, distance, and who stands behind the place. */
function Glance(p: { of: PlacePanel; facts: Facts | null; onReviews: () => void }) {
	const cells = (): Cell[] => {
		const place = p.of.found.best;
		const rated = ratingOf(p.of);
		const rating = rated?.rating ?? p.of.extras?.rating ?? place.rating ?? null;
		const away = distanceTo(place.position);
		const out: Cell[] = [];
		if (place.hours) {
			const words = statusWords(place.hours);
			out.push({ name: say("hours"), value: () => <span class="state-strong" data-look={words.look}>{words.state}</span> });
		}
		if (rating !== null)
			out.push({
				name: say("rating"),
				value: () => (
					<>
						<Icon of={icons.Star} size={16} class="glance-star" />
						{format().decimal(rating, 1)}
						<Show when={rated}>{(r) => <span class="small soft">{`\u00a0(${format().count(r().count)})`}</span>}</Show>
					</>
				),
				...(rated ? { onClick: p.onReviews } : {}),
			});
		if (place.price) out.push({ name: say("price"), value: () => place.price!.replaceAll("$", "€") });
		if (away !== null) out.push({ name: say("distance"), value: () => String(format().distance(away)) });
		if (p.of.checking || keysOf(p.of.found.by).length > 0)
			out.push({
				name: say("sources"),
				value: () => <Stripes agree={p.of.checking ? [] : (p.facts?.position?.agree ?? keysOf(p.of.found.by))} differ={p.of.checking ? [] : keysOf(p.facts?.position?.differ ?? {})} heard={p.of.checking ? [...p.of.heard, ...keysOf(p.of.found.by)] : []} silent={p.of.checking} />,
				...(p.of.checking ? {} : { onClick: () => openSources(p.of) }),
			});
		return out;
	};
	return <Cells of={cells()} />;
}

function Photos(p: { urls: string[] }) {
	const [missing, setMissing] = createSignal<string[]>([]);
	const shown = () => p.urls.filter((url) => !missing().includes(url)).slice(0, 12);
	return (
		<Show when={shown().length > 0}>
			<div class="photos" tabIndex={0} aria-label={say("photo")} role="group">
				<For each={shown()}>{(url) => <img class="photo" src={url} alt={say("photo")} loading="lazy" decoding="async" referrerpolicy="no-referrer" draggable={false} onError={() => setMissing([...missing(), url])} />}</For>
			</div>
		</Show>
	);
}

const closedOr = (h: OpeningHours, day: number, between: string) => (neverCloses(h) ? say("always_open") : ranges(h, day).join(between) || say("closed"));

function Hours(p: { of: Verdict<OpeningHours> }) {
	const [open, setOpen] = createSignal(false);
	const today = weekday(new Date());
	return (
		<Group>
			<button type="button" class="hours tap" aria-expanded={open()} onClick={() => setOpen(!open())}>
				<span class="hours-head">
					<span class="list-words">
						<span class="small soft">{say("hours")}</span>
						<HoursLine hours={p.of.value} class="row" />
					</span>
					<Stripes agree={p.of.agree} differ={keysOf(p.of.differ)} />
					<Icon of={open() ? icons.Up : icons.Down} size={18} class="soft hours-more" label={say(open() ? "less" : "more")} />
				</span>
				<span class="unfold" data-open={open() ? "" : undefined}>
					<span class="unfold-inside" inert={!open()}>
						<span class="week">
							<For each={[1, 2, 3, 4, 5, 6, 7]}>
								{(day) => (
									<span class="week-day figures" data-today={day === today ? "" : undefined}>
										<span>{capital(dayName(day))}</span>
										<span class="week-hours">{closedOr(p.of.value, day, "\n")}</span>
									</span>
								)}
							</For>
							<For each={entries(p.of.differ)}>
								{([service, other]) => (
									<span class="week-day week-other">
										<span class="small">{say("says_otherwise", serviceLabel[service])}</span>
										<span class="figures week-hours">{closedOr(other, today, "\n")}</span>
									</span>
								)}
							</For>
						</span>
					</span>
				</span>
			</button>
		</Group>
	);
}

/** A detail of a place, and who confirms it. */
interface Detail {
	name: string;
	value: string;
	mark?: JSX.Element;
	onClick?: () => void;
	href?: string;
}

function Details(p: { of: PlacePanel; facts: Facts | null }) {
	const place = () => p.of.found.best;
	const mark = (v: Verdict<unknown> | null | undefined) => v && <Stripes agree={v.agree} differ={keysOf(v.differ)} />;
	const rows = (): Detail[] => {
		const { address, phone, website, position } = place();
		const where = whereOf(place());
		const out: Detail[] = [];
		if (where) {
			const said = homely(where, address, homeCountry());
			out.push({ name: say("address"), value: said, mark: mark(p.facts?.address), onClick: () => void copy(said) });
		}
		if (phone) out.push({ name: say("phone"), value: dialled(phone), mark: mark(p.facts?.phone), href: `tel:${phone.replace(/[^\d+]/g, "")}` });
		if (website) out.push({ name: say("website"), value: host(website) ?? website, mark: mark(p.facts?.website), href: web(website) });
		if (settings().technical) {
			out.push({ name: say("coordinates"), value: decimal(position), onClick: () => void copy(decimal(position)) });
			if (p.of.elevation !== null) out.push({ name: say("elevation"), value: String(format().elevation(p.of.elevation)) });
			out.push({ name: say("about_point"), value: say("about_point_more"), mark: <Icon of={icons.Forward} size={14} class="soft" />, onClick: () => dropPin(position, null) });
		}
		return out;
	};
	return (
		<>
			<Show when={rows().length > 0}>
				<Group>
					<For each={rows()}>
						{(row, i) => (
							<>
								<Show when={i() > 0}>
									<Rule from={16} through />
								</Show>
								<Row class="detail" onClick={row.onClick} href={row.href}>
									<span class="list-words">
										<span class="small soft">{row.name}</span>
										<span class="row detail-value">{row.value}</span>
									</span>
									{row.mark}
								</Row>
							</>
						)}
					</For>
				</Group>
			</Show>
			<Show when={p.of.checking || keysOf(p.of.found.by).length > 0}>
				<Compare of={p.of} />
			</Show>
		</>
	);
}

/** The way to what each service says. */
const Compare = (p: { of: PlacePanel }) => (
	<Show when={!p.of.checking} fallback={<p class="compare small soft">{say("checking")}</p>}>
		<button type="button" class="compare small tap" onClick={() => openSources(p.of)}>
			<span class="compare-words">{say("compare_sources")}</span>
			<Icon of={icons.Forward} size={14} class="soft" />
		</button>
	</Show>
);

/** What Mapbox's records say is true of a place, those worth knowing before going. */
const ATTRIBUTES = [
	["lgbtq_friendly", icons.Rainbow, "attr_lgbtq"],
	["accommodation_wheelchair_accessible_entrance", icons.Wheelchair, "attr_wheelchair"],
	["feature_outdoor_seating", icons.Outdoor, "attr_outdoor"],
	["offering_vegan_options", icons.Vegetable, "attr_vegan"],
	["offering_vegetarian_options", icons.Vegetable, "attr_vegetarian"],
	["feature_wi_fi", icons.Wifi, "attr_wifi"],
	["service_takeout", icons.Takeaway, "attr_takeaway"],
	["dog_friendly", icons.Dog, "attr_dogs"],
	["environment_quiet", icons.Calm, "attr_quiet"],
	["feature_unisex_restroom", icons.Family, "attr_unisex"],
	["payment_type_mobile_nfc", icons.Money, "attr_contactless"],
] as const;

function Attributes(p: { of: string[] }) {
	const shown = () => ATTRIBUTES.filter(([id]) => p.of.includes(id));
	return (
		<Show when={shown().length > 0}>
			<ul class="attributes">
				<For each={shown()}>
					{([, icon, text]) => (
						<li class="small">
							<Icon of={icon} size={18} class="attribute-icon" />
							{say(text)}
						</li>
					)}
				</For>
			</ul>
		</Show>
	);
}

// ----- who says what -----

export const SourcesHead = (p: { of: SourcesPanel }) => <TitleHead title={say("who_says_what")} under={p.of.place.found.best.name} onClose={back} />;

export function SourcesBody(p: { of: SourcesPanel }) {
	const by = () => p.of.place.found.by;
	const facts = createMemo(() => factsOf(by()));
	const today = weekday(new Date());
	const text = (v: string) => v;
	return (
		<>
			<div class="stripes-explained">
				<Stripes agree={SERVICES} size="large" silent />
				<p class="small soft">{say("stripes_explained")}</p>
			</div>
			<Show when={facts().address}>{(v) => <Said title={say("address")} of={v()} words={text} />}</Show>
			<Show when={facts().position}>
				{(v) => (
					<>
						<Said title={say("position")} of={v()} words={decimal} />
						<Show when={entries(by()).length > 1}>
							<p class="spread small soft">{say("spread", spread(entries(by()).map(([, place]) => place.position)))}</p>
						</Show>
					</>
				)}
			</Show>
			<Show when={facts().hours}>{(v) => <Said title={say("hours_today")} of={v()} words={(h) => closedOr(h, today, ", ")} />}</Show>
			<Show when={facts().phone}>{(v) => <Said title={say("phone")} of={v()} words={dialled} />}</Show>
			<Show when={facts().website}>{(v) => <Said title={say("website")} of={v()} words={(url) => host(url) ?? url} />}</Show>
			<Heading text={say("name")} class="said-head" />
			<For each={SERVICES}>{(s) => <Saying service={s} text={by()[s]?.name ?? null} />}</For>
		</>
	);
}

function Said<T>(p: { title: string; of: Verdict<T>; words: (value: T) => string }) {
	const text = (s: Service): string | null => {
		const other = (p.of.differ as By<T>)[s];
		return p.of.agree.includes(s) ? p.words(p.of.value) : other === undefined ? null : p.words(other);
	};
	return (
		<>
			<Heading text={p.title} class="said-head">
				<Stripes agree={p.of.agree} differ={keysOf(p.of.differ)} />
			</Heading>
			<For each={SERVICES}>{(s) => <Saying service={s} text={text(s)} late={!p.of.agree.includes(s)} />}</For>
		</>
	);
}

const Saying = (p: { service: Service; text: string | null; late?: boolean }) => (
	<div class="saying">
		<Stripes agree={p.text === null ? [] : [p.service]} silent />
		<span class="label saying-who">{serviceLabel[p.service]}</span>
		<Switch fallback={<span class="small saying-what">{p.text}</span>}>
			<Match when={p.text === null}>
				<span class="small soft saying-what">{say("no_answer")}</span>
			</Match>
			<Match when={p.late}>
				<span class="small saying-what" data-late="">{p.text}</span>
			</Match>
		</Switch>
	</div>
);

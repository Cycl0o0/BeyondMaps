import { createMemo, For, type JSX, Match, Show, Switch } from "solid-js";
import * as icons from "../../shared/generated/icons.ts";
import { hm, hmIn, offsetIn } from "../core/format.ts";
import { dayAt, daysAhead, degrees, expected, type HalfDay, halfOf, hoursAhead, labelOf, type Outlook, type Reading, type Sky, sameCell, skyOf, type WeatherDay, type WeatherHour, type WeatherNow, whole } from "../core/weather.ts";
import { NAME, SITE } from "../data/weather.ts";
import { back } from "../model/stack.ts";
import { arrivalOf, loadWeather, openWeather } from "../model/weather.ts";
import { chosenRoute, type DirectionsPanel, type Glance, type WeatherPanel } from "../panels.ts";
import { dark } from "../state/look.ts";
import { type Load, valueOf } from "../state/observed.ts";
import { capital, dayName, failureText, locale, say, small } from "../words.ts";
import line from "./accuweather/AW_RGB_R.svg";
import stacked from "./accuweather/AW_Stacked_RGB_R.svg";
import stackedOnDark from "./accuweather/AW_Stacked_White_R.svg";
import lineOnDark from "./accuweather/AW_White_R.svg";
import { age, now } from "./clock.ts";
import { away, type Cell, Cells, Heading, Icon, IconDisc, ListRow, Notice, TitleHead, Under, WaitingRows } from "./components.tsx";

// The weather is AccuWeather's (ui/WeatherUi.kt). Its terms decide three things here: its logo, with a way to its site,
// is on every screen that shows one of its figures; its words and figures are written as they come; and nothing else is
// mixed in.

/** AccuWeather's own drawings (ui/accuweather/, as they came): in color on a light ground, in white on a dark one. */
const LOGOS = { line: [line, lineOnDark], stacked: [stacked, stackedOnDark] } as const;

/** AccuWeather's logo, which leads to its site: in a line beside a title, stacked where a line has no room. */
export const AccuWeatherMark = (p: { shape: "line" | "stacked" }) => (
	<a class="aw-mark tap" data-shape={p.shape} href={SITE} {...away(SITE)} aria-label={say("weather_site")} title={say("weather_site")}>
		<picture>
			{/* On a narrow screen the line would leave the title no room (weather.css). */}
			<Show when={p.shape === "line"}>
				<source media="(max-width: 359px)" srcset={LOGOS.stacked[dark() ? 1 : 0]} />
			</Show>
			<img class="aw-logo" src={LOGOS[p.shape][dark() ? 1 : 0]} alt={NAME} />
		</picture>
	</a>
);

const GLYPHS: Record<Sky, string> = {
	Sun: icons.Sun, Moon: icons.Moon, SunCloud: icons.SunCloud, MoonCloud: icons.MoonCloud, Cloud: icons.Cloud, Fog: icons.Fog, Rain: icons.Weather,
	Storm: icons.Storm, Snow: icons.Snow, Ice: icons.Ice, Wind: icons.Wind, Hot: icons.Hot, Cold: icons.Cold,
};
/** The app's picture for one of AccuWeather's. For one it never announced: a cloud, and its words beside it say the rest. */
const glyph = (icon: number): string => GLYPHS[skyOf(icon) ?? "Cloud"];

/** A figure before its unit, with the decimals that mean something: `4,8 km`, `996 mb`, `29.41 inHg`. */
function figure(r: Reading): string {
	const digits = r.unit === "inHg" ? 2 : r.value >= 100 || Number.isInteger(r.value) ? 0 : 1;
	return `${new Intl.NumberFormat(locale(), { minimumFractionDigits: digits, maximumFractionDigits: digits, useGrouping: false }).format(r.value)}\u00A0${r.unit}`;
}

const percent = (value: number): string => say("weather_percent", value);

/** A sentence whose hour, or day, stays on the line of the word before it: it is never left alone on the next. */
const held = (text: string, part: string): string => text.replace(` ${part}`, `\u00A0${part}`);

/** The hour of an observation, on the clock of its place. */
function observed(g: Glance): string {
	const hour = hmIn(g.now.at, g.place.zone);
	return held(say("weather_observed", hour), hour);
}

/** The chance of rain or snow, with the drop that says what the figure is. */
function Chance(p: { of: number | null; class?: string }) {
	return (
		<span class={`sky-chance small soft ${p.class ?? ""}`} role={p.of === null ? undefined : "img"} aria-label={p.of === null ? undefined : say("weather_chance", p.of)}>
			<Show when={p.of !== null}>
				<Icon of={icons.Drop} size={11} />
				<span aria-hidden="true">{percent(p.of!)}</span>
			</Show>
		</span>
	);
}

// ----- on the map -----

/**
 * The weather of what the map looks at, under its controls: the sky, the temperature, and whose they are. The upper half
 * opens the forecast, the lower one AccuWeather's site.
 */
export function WeatherChip(p: { of: Load<Glance> }) {
	const told = () => {
		const s = p.of;
		if (s.state === "busy") return say("weather_waiting");
		if (s.state === "failed") return say("weather_failed", failureText(s.failure));
		return say("weather_told", labelOf(s.value.place), degrees(s.value.now.temperature), s.value.now.text, observed(s.value));
	};
	return (
		<div class="capsule sky-chip">
			<button type="button" class="sky-open tap" aria-label={told()} title={say("weather_open")} onClick={() => openWeather()}>
				<Switch>
					<Match when={p.of.state === "busy"}>
						<span class="waiting sky-wait-disc" />
						<span class="waiting sky-wait-bar" />
					</Match>
					<Match when={p.of.state === "failed"}>
						<Icon of={icons.NoSky} size={24} class="soft" />
						<span class="sky-figure soft">—</span>
					</Match>
					<Match when={valueOf(p.of)}>
						{(g) => (
							<>
								<Icon of={glyph(g().now.icon)} size={24} class="sky-glyph" />
								<span class="sky-figure">{degrees(g().now.temperature)}</span>
							</>
						)}
					</Match>
				</Switch>
			</button>
			<span class="capsule-line" />
			<AccuWeatherMark shape="stacked" />
		</div>
	);
}

// ----- the panel -----

export const WeatherHead = (p: { of: WeatherPanel }) => (
	<TitleHead title={say("weather")} under={valueOf(p.of.place) ? labelOf(valueOf(p.of.place)!) : null} onClose={back}>
		<AccuWeatherMark shape="line" />
	</TitleHead>
);

export function WeatherBody(p: { of: WeatherPanel }) {
	const zone = () => valueOf(p.of.place)?.zone ?? null;
	// Elsewhere in the world, hours are those of the place: it is said once.
	const there = () => {
		const ahead = zone() === null ? null : offsetIn(zone()!, now());
		return ahead !== null && ahead !== -new Date(now()).getTimezoneOffset();
	};
	const link = () => valueOf(p.of.now)?.link ?? valueOf(p.of.days)?.link ?? null;
	const lost = () => (p.of.place.state === "failed" ? p.of.place.failure : null);
	return (
		<Show when={lost() === null} fallback={<Notice class="sky-notice" text={say("weather_failed", failureText(lost()!))} icon={icons.NoSky} action={say("retry")} onAction={() => loadWeather(p.of)} />}>
			<Now of={p.of.now} zone={zone()} there={there()} onRetry={() => loadWeather(p.of)} />
			<Hours of={p.of.hours} zone={zone()} />
			<Days of={p.of.days} />
			<Show when={link()}>{(href) => <div class="sky-more"><ListRow title={say("weather_more")} lead={<IconDisc icon={icons.Open} look="quiet" />} href={href()} /></div>}</Show>
		</Show>
	);
}

function Now(p: { of: Load<WeatherNow>; zone: string | null; there: boolean; onRetry: () => void }) {
	const cells = (n: WeatherNow): Cell[] => {
		const all: [string, string | null][] = [
			[say("weather_wind"), n.wind ? [whole(n.wind.speed), n.wind.from].filter((part) => part !== null).join(" ") : null],
			[say("weather_gusts"), n.gust ? whole(n.gust) : null],
			[say("weather_humidity"), n.humidity === null ? null : percent(n.humidity)],
			[say("weather_uv"), n.uv === null ? null : [String(n.uv), n.uvText].filter((part) => part !== null).join(" · ")],
			[say("weather_visibility"), n.visibility ? figure(n.visibility) : null],
			[say("weather_cloud"), n.cloud === null ? null : percent(n.cloud)],
			[say("weather_pressure"), n.pressure ? figure(n.pressure) : null],
		];
		// A figure AccuWeather does not give has no cell.
		return all.flatMap(([name, value]) => (value === null ? [] : [{ name, value: () => value }]));
	};
	return (
		<Switch>
			<Match when={p.of.state === "busy"}>
				<div class="sky-now-waiting" aria-hidden="true">
					<span class="waiting" style={{ width: "92px", height: "46px" }} />
					<span class="waiting" style={{ width: "150px", height: "18px" }} />
					<span class="waiting" style={{ width: "190px", height: "13px" }} />
				</div>
			</Match>
			<Match when={p.of.state === "failed" && p.of}>{(f) => <Notice class="sky-notice" text={say("weather_failed", failureText(f().failure))} icon={icons.NoSky} action={say("retry")} onAction={p.onRetry} />}</Match>
			<Match when={valueOf(p.of)}>
				{(n) => (
					<>
						<div class="sky-now">
							<div class="sky-now-words">
								<p class="huge">{degrees(n().temperature)}</p>
								<p class="heading clip-2">{n().text}</p>
								<Show when={n().feels}>{(feels) => <p class="body soft">{say("weather_feels", degrees(feels()))}</p>}</Show>
							</div>
							<Icon of={glyph(n().icon)} size={76} class="sky-now-glyph" />
						</div>
						{/* An observation, not this minute: its hour, and how long ago that was. */}
						<p class="sky-observed small soft">{`${say(p.there ? "weather_observed_there" : "weather_observed", hmIn(n().at, p.zone))} · ${age(n().at)}`}</p>
						<Cells of={cells(n())} />
					</>
				)}
			</Match>
		</Switch>
	);
}

function Hours(p: { of: Load<WeatherHour[]>; zone: string | null }) {
	const ahead = createMemo(() => hoursAhead(valueOf(p.of) ?? [], now()), undefined, { equals: (a, b) => a.length === b.length && a.every((h, i) => h === b[i]) });
	return (
		<>
			<Heading text={say("weather_hours")} class="sky-head" />
			<Switch>
				<Match when={p.of.state === "busy"}>
					<div class="sky-hours-waiting" aria-hidden="true">
						<For each={Array.from({ length: 6 })}>
							{() => (
								<div class="sky-hour-waiting">
									<span class="waiting" style={{ width: "34px", height: "12px" }} />
									<span class="waiting" style={{ width: "26px", height: "26px", "border-radius": "50%" }} />
									<span class="waiting" style={{ width: "28px", height: "14px" }} />
								</div>
							)}
						</For>
					</div>
				</Match>
				<Match when={p.of.state === "failed" && p.of}>{(f) => <Notice text={say("weather_hours_failed", failureText(f().failure))} icon={icons.NoSky} />}</Match>
				<Match when={p.of.state === "ready"}>
					<ul class="sky-hours" aria-label={say("weather_hours")} tabIndex={0}>
						<For each={ahead()}>
							{(h) => {
								const hour = () => hmIn(h.at, p.zone);
								const told = () => [hour(), h.text, degrees(h.temperature), h.chance === null ? null : say("weather_chance", h.chance)].filter((part) => part !== null).join(", ");
								return (
									<li class="sky-hour" title={h.text}>
										<span class="sr-only">{told()}</span>
										<span class="small soft" aria-hidden="true">{hour()}</span>
										<Icon of={glyph(h.icon)} size={26} class="sky-hour-glyph" />
										<span class="strong" aria-hidden="true">{degrees(h.temperature)}</span>
										<span class="sky-chance small soft" aria-hidden="true">
											<Show when={h.chance !== null}>
												<Icon of={icons.Drop} size={11} />
												{percent(h.chance!)}
											</Show>
										</span>
									</li>
								);
							}}
						</For>
					</ul>
				</Match>
			</Switch>
		</>
	);
}

/** The day after one written as `2026-12-19`. */
const after = (date: string): string => new Date(Date.parse(`${date}T00:00:00Z`) + 86_400_000).toISOString().slice(0, 10);

/** The name of a day written as `2026-12-19`: `Samedi`. */
const weekday = (date: string): string => dayName(new Date(`${date}T00:00:00Z`).getUTCDay() || 7);

function Days(p: { of: Load<Outlook> }) {
	const days = createMemo(() => daysAhead(valueOf(p.of)?.days ?? [], now()), undefined, { equals: (a, b) => a.length === b.length && a.every((d, i) => d === b[i]) });
	const current = () => dayAt(days(), now());
	const least = () => Math.min(...days().map((d) => d.low.value));
	const most = () => Math.max(...days().map((d) => d.high.value));
	const name = (day: WeatherDay): string => {
		const today = current();
		if (day === today) return say(halfOf(day, now()) === day.night ? "weather_tonight" : "today");
		return today && day.date === after(today.date) ? say("tomorrow") : capital(weekday(day.date));
	};
	return (
		<>
			<Heading text={say("weather_days")} class="sky-head sky-head-days" />
			<Switch>
				<Match when={p.of.state === "busy"}>
					<WaitingRows count={3} />
				</Match>
				<Match when={p.of.state === "failed" && p.of}>{(f) => <Notice text={say("weather_days_failed", failureText(f().failure))} icon={icons.NoSky} />}</Match>
				<Match when={valueOf(p.of)}>
					{(outlook) => (
						<>
							{/* AccuWeather's own sentence about them, before the days themselves. */}
							<Show when={outlook().headline}>{(headline) => <p class="sky-headline body soft">{headline()}</p>}</Show>
							<ul class="sky-days">
								<For each={days()}>
									{(day) => <DayRow of={day} half={day === current() ? halfOf(day, now()) : day.day} name={name(day)} least={least()} most={most()} strong={day === current()} />}
								</For>
							</ul>
						</>
					)}
				</Match>
			</Switch>
		</>
	);
}

function DayRow(p: { of: WeatherDay; half: HalfDay; name: string; least: number; most: number; strong: boolean }) {
	const told = () => [p.name, p.half.text, say("weather_low_high", degrees(p.of.low), degrees(p.of.high)), p.half.chance === null ? null : say("weather_chance", p.half.chance)].filter((part) => part !== null).join(", ");
	return (
		<li class="sky-day">
			<span class="sr-only">{told()}</span>
			<div class="sky-day-line" aria-hidden="true">
				<span class="sky-day-name row clip">{p.name}</span>
				<Icon of={glyph(p.half.icon)} size={24} class="sky-glyph" />
				<span class="sky-chance sky-day-chance small soft">
					<Show when={p.half.chance !== null}>
						<Icon of={icons.Drop} size={11} />
						{percent(p.half.chance!)}
					</Show>
				</span>
				<span class="sky-day-low figures soft">{degrees(p.of.low)}</span>
				<Span low={p.of.low.value} high={p.of.high.value} least={p.least} most={p.most} strong={p.strong} />
				<span class="sky-day-high figures">{degrees(p.of.high)}</span>
			</div>
			<p class="sky-day-text small soft clip-2" aria-hidden="true">
				{p.half.text}
			</p>
		</li>
	);
}

/** From the coldest to the warmest of a day, on the scale of all the days shown: today's in the accent. */
function Span(p: { low: number; high: number; least: number; most: number; strong: boolean }): JSX.Element {
	const at = (value: number) => {
		const scale = p.most - p.least > 0 ? p.most - p.least : 1;
		return Math.min(1, Math.max(0, (value - p.least) / scale)) * 100;
	};
	// Never less than a dot, which stays on the track.
	return (
		<span class="sky-span" aria-hidden="true">
			<span class="sky-span-bar" data-strong={p.strong ? "" : undefined} style={{ left: `min(${at(p.low)}%, 100% - 6px)`, width: `${at(p.high) - at(p.low)}%` }} />
		</span>
	);
}

// ----- beside other things -----

/** A place's weather in one row, with whose it is: in a conversation with Topo. */
export const SkyRow = (p: { of: Glance; onClick: () => void }) => (
	<div class="sky-row">
		<ListRow
			title={`${degrees(p.of.now.temperature)} · ${p.of.now.text}`}
			under={<Under lines={2}>{`${labelOf(p.of.place)} · ${small(observed(p.of))}`}</Under>}
			lead={<IconDisc icon={glyph(p.of.now.icon)} look="quiet" />}
			onClick={p.onClick}
			beside={<AccuWeatherMark shape="stacked" />}
		/>
	</div>
);

/** What is forecast where the way ends, for when it gets there. */
export function ArrivalSky(p: { of: DirectionsPanel }) {
	const found = createMemo(() => {
		const route = chosenRoute(p.of);
		const skies = p.of.skies;
		// Of this way's end, not of the one looked at before.
		if (!route || !skies || !sameCell(skies.at, route.geometry.at(-1))) return null;
		const at = arrivalOf(p.of, route, now());
		const forecast = expected(skies.hours, skies.days, at);
		return forecast ? { forecast, at, skies } : null;
	});
	return (
		<Show when={found()}>
			{(f) => {
				const e = () => f().forecast;
				const title = () => {
					const x = e();
					return x.by === "hour" ? `${degrees(x.hour.temperature)} · ${x.text}` : `${degrees(x.day.low)} / ${degrees(x.day.high)} · ${x.text}`;
				};
				const moment = () => {
					const x = e();
					const when = x.by === "hour" ? hm(f().at) : weekday(x.day.date);
					return held(say(x.by === "hour" ? "weather_arrival" : "weather_arrival_day", when), when);
				};
				return (
					<div class="sky-arrival sky-row">
						<ListRow
							title={title()}
							under={
								<span class="sky-parts-box small soft">
									<span class="sky-parts">
										<span class="sky-part">{moment()}</span>
										<Show when={e().chance !== null}>
											<span class="sky-part">
												<Chance of={e().chance} />
											</span>
										</Show>
									</span>
								</span>
							}
							lead={<IconDisc icon={glyph(e().icon)} look="quiet" />}
							onClick={() => openWeather(f().skies.at)}
							beside={<AccuWeatherMark shape="stacked" />}
						/>
					</div>
				);
			}}
		</Show>
	);
}

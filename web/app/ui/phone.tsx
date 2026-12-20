import { Show } from "solid-js";
import * as icons from "../../shared/generated/icons.ts";
import { hm } from "../core/format.ts";
import { ofMode } from "../generated/kinds.ts";
import { directionsTo } from "../model/directions.ts";
import { share } from "../model/links.ts";
import { map } from "../model/map.ts";
import { ageOf, isLive, phone, phonePosition } from "../model/phone.ts";
import { dropPin } from "../model/places.ts";
import { back } from "../model/stack.ts";
import { distanceTo } from "../state/position.ts";
import { settings } from "../state/settings.ts";
import { site } from "../../shared/site.ts";
import { compass, format, homeCountry, locale, say } from "../words.ts";
import { duration } from "./clock.ts";
import { ActionButton, type Cell, Cells, DiscButton, Group, Notice, Row, Rule, TitleHead } from "./components.tsx";
import { PointTools } from "./tools.tsx";

/** Where the person's phone is, as it tells it, live. In the language of the card of one's own position. */

const named = () => phone()?.name ?? site.owner.name;

/** Its address, without the country when that is the one of the browser. */
function address(): string | null {
	const p = phone()?.last?.payload;
	if (!p?.addr) return null;
	const own = new Intl.DisplayNames(locale(), { type: "region" }).of(homeCountry());
	return p.country && p.country === own && p.addr.endsWith(`, ${p.country}`) ? p.addr.slice(0, -p.country.length - 2) : p.addr;
}

export const PhoneHead = () => (
	<TitleHead title={named()} under={address()} onClose={back}>
		<Show when={phonePosition(phone())}>{(at) => <DiscButton icon={icons.Share} label={say("share")} onClick={() => void share(named(), at())} />}</Show>
	</TitleHead>
);

/** Slower than this, it is the trembling of the position. */
const MOVING = 0.8;

export function PhoneBody() {
	const last = () => phone()?.last?.payload;
	const at = () => phonePosition(phone());
	const still = () => phone()?.trip.still ?? null;
	const cells = (): Cell[] => {
		const p = last();
		const here = at();
		if (!p || !here) return [];
		const f = format();
		const away = distanceTo(here);
		const moving = still() === null && (p.spd ?? 0) >= MOVING;
		return [
			{ name: say("age"), value: () => ageOf(phone()!) },
			...(p.bat === undefined ? [] : [{ name: say("battery"), value: () => say(p.chg ? "charging" : "on_battery", p.bat) }]),
			...(moving ? [{ name: say("speed"), value: () => String(f.speed(p.spd!)) }] : []),
			...(moving && p.crs !== undefined ? [{ name: say("heading"), value: () => `${Math.round(p.crs!)}° ${compass(p.crs!)}` }] : []),
			...(away === null ? [] : [{ name: say("distance"), value: () => String(f.distance(away)) }]),
			...(p.acc === undefined ? [] : [{ name: say("accuracy"), value: () => `±\u00a0${f.distance(p.acc!)}` }]),
			...(p.alt === undefined ? [] : [{ name: say("elevation"), value: () => String(f.elevation(p.alt!)) }]),
		];
	};
	const rows = (): { name: string; value: string }[] => {
		const trip = phone()?.trip;
		return [
			...(trip?.dest ? [{ name: say("ways"), value: trip.eta ? say("arrives_at", say("going_to", trip.dest), hm(trip.eta)) : say("going_to", trip.dest) }] : []),
			...(still() !== null ? [{ name: say("metric_still"), value: `${hm(still()!)} · ${duration((Date.now() - still()!) / 1000)}` }] : []),
		];
	};
	return (
		<Show when={at()} fallback={<Notice class="notice-first" text={phone() === null ? say("phone_none") : say("phone_waiting")} icon={icons.Phone2} />}>
			{(position) => (
				<>
					<div class="actions">
						<ActionButton icon={ofMode[settings().mode]} label={say("directions")} primary onClick={() => directionsTo({ name: named(), position: position(), kind: "Place", service: null, address: {} })} />
						<ActionButton icon={icons.Target} label={say("share_see")} onClick={() => map.goTo(position(), 16.5)} />
						<ActionButton icon={icons.Pin} label={say("surroundings")} onClick={() => dropPin(position(), null)} />
					</div>
					<Show when={phone() && !isLive(phone()!)}>
						<Notice class="phone-away" text={say("phone_away", duration((phone()!.age ?? 0) / 1000))} icon={icons.Offline} />
					</Show>
					<Cells of={cells()} />
					<Show when={rows().length > 0}>
						<Group>
							{rows().map((row, i) => (
								<>
									<Show when={i > 0}>
										<Rule from={16} through />
									</Show>
									<Row class="detail">
										<span class="list-words">
											<span class="small soft">{row.name}</span>
											<span class="row">{row.value}</span>
										</span>
									</Row>
								</>
							))}
						</Group>
					</Show>
					<PointTools at={position()} name={named()} />
				</>
			)}
		</Show>
	);
}

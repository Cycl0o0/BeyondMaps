import { For, Match, Show, Switch } from "solid-js";
import * as icons from "../../shared/generated/icons.ts";
import { countOf, type Fleet, nearestRentals, type Rental, type Ride } from "../core/rentals.ts";
import { ofRide } from "../map/rides.ts";
import { directionsTo } from "../model/directions.ts";
import { openRental, openRentals, RENTALS_AROUND_M, retryRentals } from "../model/rentals.ts";
import { back } from "../model/stack.ts";
import type { HomePanel, RentalPanel, RentalsPanel } from "../panels.ts";
import { valueOf } from "../state/observed.ts";
import { distanceTo, fix } from "../state/position.ts";
import { count, failureText, format, type Plural, say } from "../words.ts";
import { age } from "./clock.ts";
import { ActionButton, Heading, IconDisc, ListRow, Notice, Rule, TitleHead, Under, WaitingRows } from "./components.tsx";

/** The shared bikes, scooters and cars: on the home card, around the person, and one station or spot (ui/RentalsUi.kt). */

const PLURALS: Record<Ride, [Plural, Plural]> = {
	Bike: ["rent_bike", "rent_ebike"],
	CargoBike: ["rent_cargo", "rent_cargo"],
	Scooter: ["rent_scooter", "rent_scooter"],
	Moped: ["rent_moped", "rent_emoped"],
	Car: ["rent_car", "rent_ecar"],
	Other: ["rent_other", "rent_other"],
};

/** `5 vélos électriques`, `2 trottinettes`. */
export const fleetName = (f: Fleet): string => count(PLURALS[f.ride][f.electric ? 1 : 0], f.count);

/** What a spot holds, in words; an empty station says it is, and how many places it has to leave one. */
export function fleetText(r: Rental): string {
	const parts = (r.fleet.length > 0 ? r.fleet : [{ ride: r.ride, electric: false, count: 0 }]).map(fleetName);
	return [...parts, ...(r.docks === null ? [] : [count("rent_docks", r.docks)])].join(" · ");
}

/** The disc of a shared vehicle: as on the map, white on black; quiet when there is none to take. */
const RideDisc = (p: { ride: Ride; empty?: boolean }) => <IconDisc icon={ofRide[p.ride]} look={p.empty ? "soft" : "ride"} />;

/** A station by its name, vehicles in the street by their operator; then what is there, and whose it is. */
export function RentalRow(p: { of: Rental; onClick: () => void }) {
	const away = () => distanceTo(p.of.at);
	return (
		<ListRow
			title={p.of.station ?? p.of.operator.name}
			under={<Under>{[fleetText(p.of), p.of.station ? p.of.operator.name : null].filter(Boolean).join(" · ")}</Under>}
			lead={<RideDisc ride={p.of.ride} empty={countOf(p.of) === 0 || !p.of.open} />}
			trailing={<Show when={away()}>{(d) => <span class="figures soft">{String(format().distance(d()))}</span>}</Show>}
			onClick={p.onClick}
		/>
	);
}

/** On the home card: the nearest of each operator and each sort, three at most. Nothing while it is asked for. */
export function RentalsNearby(p: { of: HomePanel }) {
	const near = () => {
		const all = valueOf(p.of.rentals);
		const here = fix()?.position;
		return all && here ? nearestRentals(all, here).slice(0, 3) : [];
	};
	return (
		<Show when={near().length > 0}>
			<div class="rentals-near">
				<Heading text={say("rentals")} onClick={openRentals}>
					<Show when={p.of.rentalsAsked}>{(at) => <span class="small soft">{age(at())}</span>}</Show>
				</Heading>
				<For each={near()}>
					{(r, i) => (
						<>
							<Show when={i() > 0}>
								<Rule from={72} />
							</Show>
							<RentalRow of={r} onClick={() => openRental(r, p.of.rentalsAsked)} />
						</>
					)}
				</For>
			</div>
		</Show>
	);
}

const within = () => say("rentals_within", String(format().distance(RENTALS_AROUND_M)));

export const RentalsHead = (p: { of: RentalsPanel }) => <TitleHead title={say("rentals")} under={[within(), p.of.asked ? age(p.of.asked) : null].filter(Boolean).join(" · ")} onClose={back} />;

export function RentalsBody(p: { of: RentalsPanel }) {
	const shown = () => (valueOf(p.of.rentals) ?? []).filter((r) => countOf(r) > 0 || r.docked).slice(0, 60);
	return (
		<Switch>
			<Match when={p.of.rentals.state === "busy"}>
				<WaitingRows count={6} />
			</Match>
			<Match when={p.of.rentals.state === "failed" && p.of.rentals}>
				{(f) => <Notice text={failureText(f().failure)} icon={icons.Offline} action={say("retry")} onAction={() => retryRentals(p.of)} />}
			</Match>
			<Match when={p.of.rentals.state === "ready"}>
				<Show when={shown().length > 0} fallback={<Notice text={say("rentals_none", String(format().distance(RENTALS_AROUND_M)))} icon={icons.Bike} />}>
					<For each={shown()}>
						{(r, i) => (
							<>
								<Show when={i() > 0}>
									<Rule from={72} />
								</Show>
								<RentalRow of={r} onClick={() => openRental(r, p.of.asked)} />
							</>
						)}
					</For>
					<p class="small soft rentals-by">{say("rentals_by")}</p>
				</Show>
			</Match>
		</Switch>
	);
}

export function RentalHead(p: { of: RentalPanel }) {
	const r = () => p.of.rental;
	const under = () => {
		const away = distanceTo(r().at);
		return [r().station ? r().operator.name : null, away === null ? null : String(format().distance(away)), p.of.asked ? age(p.of.asked) : null].filter(Boolean).join(" · ") || null;
	};
	return <TitleHead title={r().station ?? r().operator.name} under={under()} onClose={back} />;
}

export function RentalBody(p: { of: RentalPanel }) {
	const r = () => p.of.rental;
	const fleet = () => (r().fleet.length > 0 ? r().fleet : [{ ride: r().ride, electric: false, count: 0 }]);
	return (
		<>
			<div class="actions" data-wide-first="">
				<ActionButton icon={icons.Walk} label={say("directions")} primary onClick={() => directionsTo({ name: r().station ?? r().operator.name, position: r().at, kind: "Place", service: null, address: {} }, "Walk")} />
				<Show when={r().link} fallback={<ActionButton icon={icons.Search} label={say("rent_find")} href={`https://www.google.com/search?q=${encodeURIComponent(r().operator.name)}`} />}>
					{(link) => <ActionButton icon={icons.Open} label={say("rent")} href={link()} />}
				</Show>
			</div>
			<Show when={!r().open}>
				<Notice text={say("rental_closed")} icon={icons.Closed} />
			</Show>
			<div class="rental-fleet">
				<For each={fleet()}>{(f) => <ListRow title={fleetName(f)} lead={<RideDisc ride={f.ride} empty={f.count === 0} />} />}</For>
				<Show when={r().docks !== null}>
					<ListRow title={count("rent_docks", r().docks!)} lead={<IconDisc icon={icons.Parking} look="quiet" />} />
				</Show>
			</div>
			<Show when={r().address}>{(a) => <p class="body soft rental-note">{a()}</p>}</Show>
			<Show when={!r().station && !r().docked}>
				<p class="body soft rental-note">{say("rental_street")}</p>
			</Show>
			<p class="small soft rentals-by">{say("rentals_by")}</p>
		</>
	);
}

import type { JSX } from "solid-js";
import type { Panel } from "../panels.ts";
import { AlertsBody, AlertsHead } from "./alerts.tsx";
import { AskBody, AskHead, PromptBar } from "./ask.tsx";
import { EmissionsBody } from "./emissions.tsx";
import { RentalBody, RentalHead, RentalsBody, RentalsHead } from "./rentals.tsx";
import { TitleHead } from "./components.tsx";
import { back } from "../model/stack.ts";
import { say } from "../words.ts";
import { PanelFrame } from "./card.tsx";
import { DirectionsBody, DirectionsHead, StepsBody, StepsHead } from "./directions.tsx";
import { HomeBody, HomeHead } from "./home.tsx";
import { PairingBody, PairingHead } from "./pairing.tsx";
import { PhoneBody, PhoneHead } from "./phone.tsx";
import { PlaceBody, PlaceHead, SourcesBody, SourcesHead } from "./place.tsx";
import { HereBody, HereHead } from "./point.tsx";
import { ResultsBody, ResultsHead, SearchBody, SearchHead } from "./search.tsx";
import { MeasureBody, MeasureHead, ReachBody, ReachHead } from "./tools.tsx";
import { RunBody, RunHead, StopBody, StopHead } from "./trips.tsx";
import { WeatherBody, WeatherHead } from "./weather.tsx";
import { DevicesBody, DevicesHead, IncidentBody, IncidentHead, MapBody, MapHead, SavedBody, SavedHead, SettingsBody, SettingsHead, UsageBody, UsageHead } from "./yours.tsx";

/** What the card shows of each panel: its head, which stays, and its body, which scrolls. */
export function contentOf(p: Panel): JSX.Element {
	switch (p.type) {
		case "home":
			return <PanelFrame of={p} head={<HomeHead />}><HomeBody of={p} /></PanelFrame>;
		case "search":
			return <PanelFrame of={p} head={<SearchHead of={p} />}><SearchBody of={p} /></PanelFrame>;
		case "results":
			return <PanelFrame of={p} head={<ResultsHead of={p} />}><ResultsBody of={p} /></PanelFrame>;
		case "place":
			return <PanelFrame of={p} head={<PlaceHead of={p} />}><PlaceBody of={p} /></PanelFrame>;
		case "sources":
			return <PanelFrame of={p} head={<SourcesHead of={p} />}><SourcesBody of={p} /></PanelFrame>;
		case "here":
			return <PanelFrame of={p} head={<HereHead of={p} />}><HereBody of={p} /></PanelFrame>;
		case "directions":
			return <PanelFrame of={p} head={<DirectionsHead of={p} />}><DirectionsBody of={p} /></PanelFrame>;
		case "steps":
			return <PanelFrame of={p} head={<StepsHead of={p} />}><StepsBody of={p} /></PanelFrame>;
		case "stop":
			return <PanelFrame of={p} head={<StopHead of={p} />}><StopBody of={p} /></PanelFrame>;
		case "run":
			return <PanelFrame of={p} head={<RunHead of={p} />}><RunBody of={p} /></PanelFrame>;
		case "rentals":
			return <PanelFrame of={p} head={<RentalsHead of={p} />}><RentalsBody of={p} /></PanelFrame>;
		case "rental":
			return <PanelFrame of={p} head={<RentalHead of={p} />}><RentalBody of={p} /></PanelFrame>;
		case "emissions":
			return <PanelFrame of={p} head={<TitleHead title={say("co2_title")} under={say("co2_by")} onClose={back} />}><EmissionsBody of={p} /></PanelFrame>;
		case "alerts":
			return <PanelFrame of={p} head={<AlertsHead of={p} />}><AlertsBody of={p} /></PanelFrame>;
		case "reach":
			return <PanelFrame of={p} head={<ReachHead of={p} />}><ReachBody of={p} /></PanelFrame>;
		case "measure":
			return <PanelFrame of={p} head={<MeasureHead of={p} />}><MeasureBody of={p} /></PanelFrame>;
		case "incident":
			return <PanelFrame of={p} head={<IncidentHead of={p} />}><IncidentBody of={p} /></PanelFrame>;
		case "phone":
			return <PanelFrame of={p} head={<PhoneHead />}><PhoneBody /></PanelFrame>;
		case "saved":
			return <PanelFrame of={p} head={<SavedHead />}><SavedBody /></PanelFrame>;
		case "map":
			return <PanelFrame of={p} head={<MapHead />}><MapBody /></PanelFrame>;
		case "settings":
			return <PanelFrame of={p} head={<SettingsHead />}><SettingsBody /></PanelFrame>;
		case "usage":
			return <PanelFrame of={p} head={<UsageHead />}><UsageBody of={p} /></PanelFrame>;
		case "devices":
			return <PanelFrame of={p} head={<DevicesHead />}><DevicesBody of={p} /></PanelFrame>;
		case "pairing":
			return <PanelFrame of={p} head={<PairingHead />}><PairingBody /></PanelFrame>;
		case "weather":
			return <PanelFrame of={p} head={<WeatherHead of={p} />}><WeatherBody of={p} /></PanelFrame>;
		case "ask":
			return <PanelFrame of={p} head={<AskHead of={p} />} foot={<PromptBar of={p} />}><AskBody of={p} /></PanelFrame>;
	}
}

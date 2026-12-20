/**
 * What the page of a live position says, and how it writes figures: in the words of the app (res/values, core/Format.kt),
 * in French or in English.
 */

export type Language = "fr" | "en";

/** The first language of the browser the page speaks; English for those who have neither. */
export function languageOf(languages: readonly string[]): Language {
	return languages.find((l) => /^(fr|en)\b/i.test(l))?.toLowerCase().startsWith("fr") ? "fr" : "en";
}

/** Miles and feet for the three countries that use them. */
export function imperialIn(languages: readonly string[]): boolean {
	return /-(US|LR|MM)\b/i.test(languages[0] ?? "");
}

const NB = "\u00A0";

const FR = {
	position: "Position en direct",
	map: "Carte de la position",
	handle: "Replier ou déplier la fiche",

	// How old the position is, and what becomes of the share.
	justNow: "à l’instant",
	seconds: (s: number) => `il y a ${s}${NB}s`,
	ago: (duration: string) => `il y a ${duration}`,
	live: (age: string) => `En direct · ${age}`,
	quiet: (duration: string) => `Sans nouvelles depuis ${duration}`,
	lost: (age: string) => `Connexion perdue · ${age}`,
	stopped: (time: string) => `Partage terminé à ${time}`,
	expired: (time: string) => `Temps écoulé à ${time}`,
	arrived: (time: string) => `Destination atteinte à ${time}`,
	lastSeen: (time: string) => `position de ${time}`,

	// What it means, and what to do about it.
	quietAbout: "Son téléphone n’envoie plus rien : plus de réseau, ou plus de batterie. La page reprendra d’elle-même.",
	quietLow: (battery: string) => `Son téléphone n’envoie plus rien. Sa batterie était à ${battery}.`,
	lostAbout: "Cette page n’a plus de connexion. Voici la dernière position reçue.",
	overAbout: "Voici la dernière position reçue. Pour suivre encore, demande un nouveau lien.",
	arrivedAbout: (place: string) => `${place} : le partage s’est arrêté à l’arrivée.`,
	noMap: "La carte ne peut pas s’afficher dans ce navigateur. L’itinéraire s’ouvre dans ton app de cartes.",
	retry: "Réessayer",

	// When there is nothing to show.
	waiting: ["En attente de la position", "Elle s’affichera dès que le téléphone l’enverra."],
	offline: ["Pas de connexion", "La position s’affichera dès que la connexion reviendra."],
	gone: ["Rien à ce lien", "Le partage est terminé, ou le lien a été coupé. Demande-en un nouveau à la personne qui te l’a envoyé."],
	cut: ["Ce lien est incomplet", "Après le # se trouve la clé qui ouvre la position, et il en manque une partie. Demande le lien à nouveau, et ouvre-le en entier."],
	bare: ["Position en direct", "Cette page montre où se trouve une personne, avec le lien qu’elle envoie. Sans ce lien, il n’y a rien à voir."],
	old: ["Navigateur trop ancien", "Il ne sait pas ouvrir une position scellée. Mets-le à jour, ou ouvre le lien avec un autre."],
	sealed: ["Position illisible", "Ce que le téléphone envoie ne s’ouvre pas avec ce lien. Demande-en un nouveau."],

	noAddress: "L’adresse n’est pas partagée.",
	directions: "Itinéraire",
	coordinates: "Coordonnées",
	copyCoordinates: "Copier les coordonnées",
	copied: "Copiées",
	follow: (name?: string) => (name ? `Suivre ${name}` : "Suivre"),
	closer: "Zoomer",
	farther: "Dézoomer",
	north: "Nord en haut",

	speed: "Vitesse",
	heading: "Cap",
	points: ["N", "NE", "E", "SE", "S", "SO", "O", "NO"],
	accuracy: "Précision",
	battery: "Batterie",
	charging: "en charge",
	still: "Ici depuis",
	arrival: "arrivée",
	expected: "arrivée prévue",
	timeLeft: "encore en route",
	modes: { drive: "En voiture", transit: "En transports", walk: "À pied", cycle: "À vélo" },
	towards: (place: string) => `vers ${place}`,

	left: (duration: string, time: string) => `Reste ${duration} · jusqu’à ${time}`,
	untilStopped: "Jusqu’à ce que le partage soit arrêté",
	untilThere: "Jusqu’à l’arrivée",
	tomorrow: (time: string) => `demain ${time}`,
	yesterday: (time: string) => `hier ${time}`,

	/** The state, for the title of the tab. */
	tab: { live: "en direct", quiet: "sans nouvelles", lost: "connexion perdue", over: "partage terminé", arrived: "à destination" },
	/** Said aloud when the state changes. */
	said: {
		live: (where: string) => `En direct : ${where}.`,
		back: "De nouveau en direct.",
		quiet: "Plus de nouvelles depuis deux minutes.",
		lost: "Connexion perdue. Nouvel essai en cours.",
		copied: "Coordonnées copiées.",
	},

	spot: {
		place: "Lieu partagé",
		route: "Trajet partagé",
		by: (name: string) => `Partagé par ${name}`,
		map: "Carte du lieu",
		routeMap: "Carte du trajet",
		copy: "Copier l’adresse",
		copied: "Copiée",
		saidCopied: "Adresse copiée.",
		call: "Appeler",
		website: "Site web",
		duration: "Durée",
		distance: "Distance",
		leave: "Départ",
		arrive: "Arrivée",
		via: (roads: string) => `par ${roads}`,
		quiet: "Tranquille : pistes cyclables et petites rues",
		walk: "Marche",
		line: (line: string) => `Ligne ${line}`,
		towards: (place: string) => `vers ${place}`,
		from: (place: string) => `de ${place}`,
		modes: { drive: "En voiture", transit: "En transports", walk: "À pied", cycle: "À vélo" },
		to: (way: string, place: string) => `${way} vers ${place}`,
		app: "Envoyé avec BeyondMaps",
		broken: ["Ce lien est incomplet", "Après le # se trouve le lieu lui-même, et il en manque une partie. Demande le lien à nouveau, et ouvre-le en entier."],
		bare: ["Lieu partagé", "Cette page montre un lieu ou un trajet, avec le lien qu’on t’envoie. Sans ce lien, il n’y a rien à voir."],
		old: ["Navigateur trop ancien", "Il ne sait pas ouvrir ce lien. Mets-le à jour, ou ouvre le lien avec un autre."],
	},
	join: {
		title: (name: string) => `Une invitation pour ${name}`,
		about: (host: string) => `Avec elle, ton téléphone partage ta position en direct par ${host}. Tu choisis quand, avec qui et pour combien de temps.`,
		open: "Ouvrir dans l’app",
		copy: "Copier l’invitation",
		copied: "Copiée",
		steps: [
			"Installe l’app sur ce téléphone Android : la personne qui t’invite l’a pour toi.",
			"Reviens à cette page et ouvre l’invitation dans l’app.",
			"Si rien ne s’ouvre, copie l’invitation, puis colle-la dans l’app, là où elle propose de partager.",
		],
		secret: "Une invitation est une clé personnelle : qui l’a partage en ton nom. Garde-la pour toi.",
		broken: ["Cette invitation est incomplète", "Après le # se trouve l’invitation elle-même, et il en manque une partie. Demande le lien à nouveau, et ouvre-le en entier."],
	},
};

export type Words = typeof FR;

const EN: Words = {
	position: "Live position",
	map: "Map of the position",
	handle: "Fold or unfold the card",

	justNow: "just now",
	seconds: (s) => `${s}${NB}s ago`,
	ago: (duration) => `${duration} ago`,
	live: (age) => `Live · ${age}`,
	quiet: (duration) => `No news for ${duration}`,
	lost: (age) => `Connection lost · ${age}`,
	stopped: (time) => `Share ended at ${time}`,
	expired: (time) => `Time was up at ${time}`,
	arrived: (time) => `Destination reached at ${time}`,
	lastSeen: (time) => `position of ${time}`,

	quietAbout: "Their phone has stopped sending: no signal, or no battery. The page will pick up again by itself.",
	quietLow: (battery) => `Their phone has stopped sending. Its battery was at ${battery}.`,
	lostAbout: "This page has lost its connection. Here is the last position received.",
	overAbout: "Here is the last position received. To keep following, ask for a new link.",
	arrivedAbout: (place) => `${place}: the share ended on arrival.`,
	noMap: "This browser cannot show the map. Directions open in your own map app.",
	retry: "Retry",

	waiting: ["Waiting for the position", "It will show as soon as the phone sends it."],
	offline: ["No connection", "The position will show as soon as the connection is back."],
	gone: ["Nothing at this link", "The share has ended, or the link was cut short. Ask the person who sent it for a new one."],
	cut: ["This link is incomplete", "After the # comes the key that opens the position, and part of it is missing. Ask for the link again and open it whole."],
	bare: ["Live position", "This page shows where someone is, from the link they send. Without that link there is nothing to see."],
	old: ["This browser is too old", "It cannot open a sealed position. Update it, or open the link in another one."],
	sealed: ["Unreadable position", "What the phone sends does not open with this link. Ask for a new one."],

	noAddress: "The address is not shared.",
	directions: "Directions",
	coordinates: "Coordinates",
	copyCoordinates: "Copy the coordinates",
	copied: "Copied",
	follow: (name) => (name ? `Follow ${name}` : "Follow"),
	closer: "Zoom in",
	farther: "Zoom out",
	north: "North up",

	speed: "Speed",
	heading: "Heading",
	points: ["N", "NE", "E", "SE", "S", "SW", "W", "NW"],
	accuracy: "Accuracy",
	battery: "Battery",
	charging: "charging",
	still: "Here since",
	arrival: "arrival",
	expected: "expected arrival",
	timeLeft: "still on the way for",
	modes: { drive: "By car", transit: "By public transport", walk: "On foot", cycle: "By bike" },
	towards: (place) => `to ${place}`,

	left: (duration, time) => `${duration} left · until ${time}`,
	untilStopped: "Until the share is stopped",
	untilThere: "Until they arrive",
	tomorrow: (time) => `tomorrow ${time}`,
	yesterday: (time) => `yesterday ${time}`,

	tab: { live: "live", quiet: "no news", lost: "connection lost", over: "share ended", arrived: "arrived" },
	said: {
		live: (where) => `Live: ${where}.`,
		back: "Live again.",
		quiet: "No news for two minutes.",
		lost: "Connection lost. Trying again.",
		copied: "Coordinates copied.",
	},

	spot: {
		place: "Shared place",
		route: "Shared way",
		by: (name: string) => `Shared by ${name}`,
		map: "Map of the place",
		routeMap: "Map of the way",
		copy: "Copy the address",
		copied: "Copied",
		saidCopied: "Address copied.",
		call: "Call",
		website: "Website",
		duration: "Duration",
		distance: "Distance",
		leave: "Leave",
		arrive: "Arrive",
		via: (roads: string) => `via ${roads}`,
		quiet: "Quiet: cycle paths and small streets",
		walk: "Walk",
		line: (line: string) => `Line ${line}`,
		towards: (place: string) => `towards ${place}`,
		from: (place: string) => `from ${place}`,
		modes: { drive: "By car", transit: "By public transport", walk: "On foot", cycle: "By bike" },
		to: (way: string, place: string) => `${way} to ${place}`,
		app: "Sent with BeyondMaps",
		broken: ["This link is incomplete", "After the # comes the place itself, and part of it is missing. Ask for the link again, and open it whole."],
		bare: ["Shared place", "This page shows a place or a way, with the link someone sends you. Without that link, there is nothing to see."],
		old: ["Browser too old", "It cannot open this link. Update it, or open the link with another one."],
	},
	join: {
		title: (name) => `An invitation for ${name}`,
		about: (host) => `With it, your phone shares your live position through ${host}. You choose when, with whom and for how long.`,
		open: "Open in the app",
		copy: "Copy the invitation",
		copied: "Copied",
		steps: [
			"Install the app on this Android phone: the person who invites you has it for you.",
			"Come back to this page and open the invitation in the app.",
			"If nothing opens, copy the invitation and paste it in the app, where it offers to share.",
		],
		secret: "An invitation is a personal key: whoever has it shares under your name. Keep it to yourself.",
		broken: ["This invitation is incomplete", "After the # comes the invitation itself, and part of it is missing. Ask for the link again and open it whole."],
	},
};

export const wordsIn = (language: Language): Words => (language === "fr" ? FR : EN);

/** A value and its unit, apart: the value may be set larger. */
export type Measure = [value: string, unit: string];
export const together = ([value, unit]: Measure): string => `${value}${NB}${unit}`;

const METERS_PER_MILE = 1_609.344;
const METERS_PER_FOOT = 0.3048;
const MINUTE = 60_000;
const DAY = 24 * 60 * MINUTE;

/** Figures as the app writes them. Symbols (m, km, min, h) are the same in both languages. */
export class Figures {
	#words: Words;
	#language: Language;
	#imperial: boolean;
	#clock = new Intl.DateTimeFormat("en-GB", { hour: "2-digit", minute: "2-digit", hourCycle: "h23" });
	#weekday: Intl.DateTimeFormat;
	#date: Intl.DateTimeFormat;

	constructor(language: Language, imperial: boolean) {
		this.#words = wordsIn(language);
		this.#language = language;
		this.#imperial = imperial;
		this.#weekday = new Intl.DateTimeFormat(language, { weekday: "short" });
		this.#date = new Intl.DateTimeFormat(language, { day: "numeric", month: "short" });
	}

	#decimal(value: number, digits: number): string {
		return value.toLocaleString(this.#language, { minimumFractionDigits: digits, maximumFractionDigits: digits });
	}

	distance(meters: number): Measure {
		const m = Math.max(0, meters);
		const round = (value: number, step: number) => String(Math.round(value / step) * step);
		if (this.#imperial) {
			const miles = m / METERS_PER_MILE;
			return miles < 0.1 ? [round(m / METERS_PER_FOOT, m < 60 ? 10 : 50), "ft"] : miles < 10 ? [this.#decimal(miles, 1), "mi"] : [String(Math.round(miles)), "mi"];
		}
		if (m < 20) return [String(Math.round(m)), "m"];
		if (m < 200) return [round(m, 5), "m"];
		if (m < 995) return [round(m, 10), "m"];
		return m < 9_950 ? [this.#decimal(m / 1000, 1), "km"] : [String(Math.round(m / 1000)), "km"];
	}

	/** How far the dot may be from the truth: a small distance is worth its feet. */
	accuracy(meters: number): string {
		const measure: Measure = this.#imperial && meters < 160 ? [String(Math.max(1, Math.round(meters / METERS_PER_FOOT))), "ft"] : this.distance(Math.max(1, meters));
		return `±${NB}${together(measure)}`;
	}

	speed(metersPerSecond: number): Measure {
		return this.#imperial ? [String(Math.round((metersPerSecond * 3600) / METERS_PER_MILE)), "mph"] : [String(Math.round(metersPerSecond * 3.6)), "km/h"];
	}

	/** `270° O`: eight directions, in the language of the page. */
	heading(degrees: number): string {
		const turn = ((degrees % 360) + 360) % 360;
		return `${Math.round(turn) % 360}° ${this.#words.points[Math.floor((turn + 22.5) / 45) % 8]!}`;
	}

	percent(value: number): string {
		return `${Math.round(value)}${this.#language === "fr" ? NB : ""}%`;
	}

	/** `12 min`, `1 h 05`, `2 d 3 h` (never zero minutes). */
	duration(milliseconds: number): string {
		const minutes = this.minutes(milliseconds);
		if (minutes < 60) return `${minutes}${NB}min`;
		if (minutes < 24 * 60) return `${Math.floor(minutes / 60)}${NB}h${NB}${String(minutes % 60).padStart(2, "0")}`;
		return `${Math.floor(minutes / 1440)}${NB}${this.#language === "fr" ? "j" : "d"}${NB}${Math.floor((minutes % 1440) / 60)}${NB}h`;
	}

	minutes(milliseconds: number): number {
		return Math.max(1, Math.round(milliseconds / MINUTE));
	}

	/** Time left in two parts, as the card of a trip writes it: `12 min`, `1:05 h`. */
	timeLeft(milliseconds: number): Measure {
		const minutes = this.minutes(milliseconds);
		return minutes < 60 ? [String(minutes), "min"] : [`${Math.floor(minutes / 60)}:${String(minutes % 60).padStart(2, "0")}`, "h"];
	}

	/** How old something is: `à l’instant`, `il y a 40 s`, `il y a 2 min`. */
	age(milliseconds: number): string {
		const seconds = Math.floor(Math.max(0, milliseconds) / 1000);
		return seconds < 25 ? this.#words.justNow : seconds < 60 ? this.#words.seconds(seconds) : this.#words.ago(this.duration(milliseconds));
	}

	time(at: number): string {
		return this.#clock.format(at);
	}

	/** A time, with its day when that is not today. */
	moment(at: number, now: number): string {
		const time = this.time(at);
		const midnight = (ms: number) => new Date(ms).setHours(0, 0, 0, 0);
		const days = Math.round((midnight(at) - midnight(now)) / DAY);
		if (days === 0) return time;
		if (days === 1) return this.#words.tomorrow(time);
		if (days === -1) return this.#words.yesterday(time);
		return `${Math.abs(days) < 7 ? this.#weekday.format(at) : this.#date.format(at)} ${time}`;
	}
}

/** `44.837800, -0.579200`: the form every map reads. */
export const decimal = (lat: number, lon: number): string => `${lat.toFixed(6)}, ${lon.toFixed(6)}`;

/**
 * The street, and under it the rest of the address. The country goes without saying for who lives there: `region` is
 * that of the browser.
 */
export function placeOf(address: string | undefined, country: string | undefined, region: string | undefined, language: Language): { street: string; town: string } | null {
	const [street, ...rest] = (address ?? "").split(", ").map((part) => part.trim()).filter(Boolean);
	if (street === undefined) {
		return null;
	}
	if (country !== undefined && region !== undefined && rest.at(-1) === country && rest.length > 1) {
		// The phone wrote it in its own language, which may not be the page's.
		const names = [language, "fr", "en"].map((l) => new Intl.DisplayNames([l], { type: "region", fallback: "none" }).of(region));
		if (names.includes(country)) {
			rest.pop();
		}
	}
	return { street, town: rest.join(", ") };
}

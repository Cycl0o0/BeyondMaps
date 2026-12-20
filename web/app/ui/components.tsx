import { For, type JSX, Match, Show, Switch } from "solid-js";
import * as icons from "../../shared/generated/icons.ts";
import { contrast, inkOn } from "../../shared/palette.ts";
import { site } from "../../shared/site.ts";
import { isAddress, type Kind, SERVICES, type Service, serviceLabel } from "../core/place.ts";
import { ofKind } from "../generated/kinds.ts";
import { shades } from "../state/look.ts";
import type { Role } from "../state/places.ts";
import { say } from "../words.ts";

/** An icon of the app. Without a [label] it says nothing to those who do not see it. */
export const Icon = (p: { of: string; size: number; label?: string; class?: string }) => (
	<svg class={`icon ${p.class ?? ""}`} viewBox="0 0 256 256" width={p.size} height={p.size} role={p.label ? "img" : undefined} aria-label={p.label} aria-hidden={p.label ? undefined : "true"}>
		<path d={p.of} />
	</svg>
);

// ----- the stripes -----

/**
 * Four stripes as a meter, in the colors the theme gives the services. Each service has its stripe: full when it stands
 * behind the answer, out of line when it says something else, dashed when it has nothing to say. While the services are
 * being asked, each stripe runs out as its service answers, then falls in or out of line.
 */
export function Stripes(p: { agree: readonly Service[]; differ?: readonly Service[]; heard?: readonly Service[]; size?: "large"; silent?: boolean }) {
	const differ = () => p.differ ?? [];
	const full = (s: Service) => p.agree.includes(s) || differ().includes(s) || (p.heard?.includes(s) ?? false);
	const names = (list: readonly Service[]) => list.map((s) => serviceLabel[s]).join(", ");
	const words = () => (p.silent ? undefined : differ().length === 0 ? say("stripes_agree", names(p.agree)) : say("stripes_differ", names(p.agree), names(differ())));
	// A stripe close to the card's own color needs its edge: a dark one by day, a pale one at night.
	const faint = (i: number) => contrast(shades().stripes[i]!, shades().card) < 2;
	return (
		<svg class="stripes" data-large={p.size === "large" ? "" : undefined} viewBox="0 0 27 18" role={words() ? "img" : undefined} aria-label={words()} aria-hidden={words() ? undefined : "true"}>
			<title>{words()}</title>
			<For each={SERVICES}>
				{(s, i) => (
					<g class="stripe" data-service={s} data-faint={faint(i()) ? "" : undefined}>
						<line x1="1" x2="21" y1={i() * 4.5 + 2.25} y2={i() * 4.5 + 2.25} data-hidden={full(s) ? "" : undefined} />
						<rect x="0.5" y={i() * 4.5 + 0.5} width="21" height="3.5" rx="1.2" data-full={full(s) ? "" : undefined} data-out={differ().includes(s) ? "" : undefined} />
					</g>
				)}
			</For>
		</svg>
	);
}

/** The four stripes in a disc: the services together. */
export const StripesDisc = () => (
	<svg class="stripes-disc" viewBox="0 0 42 42" width="42" height="42" aria-hidden="true">
		<clipPath id="stripes-disc">
			<circle cx="21" cy="21" r="21" />
		</clipPath>
		<g clip-path="url(#stripes-disc)">
			<For each={SERVICES}>{(s, i) => <rect y={i() * 10.5} width="42" height="11" data-service={s} />}</For>
		</g>
		<circle cx="21" cy="21" r="20.25" class="stripes-disc-edge" />
	</svg>
);

/** The button to one's own things: the picture the site was given, a file of its own, or a figure when it has none. */
export const MeDisc = () => (
	<Show
		when={site.owner.picture}
		fallback={
			<span class="me-disc">
				<Icon of={icons.Person} size={24} />
			</span>
		}
	>
		{(picture) => <img class="me-disc" src={picture()} alt="" width="48" height="48" draggable={false} />}
	</Show>
);

// ----- discs -----

/** A round button for a panel's own controls: close, share, edit. The disc is drawn smaller than what can be touched. */
export const DiscButton = (p: { icon: string; label: string; onClick: (event: MouseEvent) => void; look?: "plain" | "action" | "card" | "soft" | "line"; size?: 24 | 28 | 36 | 42; class?: string; expanded?: boolean }) => (
	<button type="button" class={`disc-button ${p.class ?? ""}`} data-look={p.look ?? "soft"} data-size={p.size ?? 36} aria-label={p.label} title={p.label} aria-expanded={p.expanded} onClick={p.onClick}>
		<span class="disc tap">
			<Icon of={p.icon} size={(p.size ?? 36) * 0.5} />
		</span>
	</button>
);

export type DiscLook = "action" | "quiet" | "kept" | "work" | "soft" | "ride";

/** An icon on a disc, as things are shown in lists. */
export const IconDisc = (p: { icon: string; look?: DiscLook; size?: 38 | 42 | 54 | 62 }) => (
	<span class="icon-disc" data-look={p.look ?? "action"} data-size={p.size ?? 42}>
		<Icon of={p.icon} size={p.size === 62 ? 29 : (p.size ?? 42) * 0.52} />
	</span>
);

/** The look of one's own places, the same wherever they appear, on the map too. */
export const roleLook: Record<Role, DiscLook> = { Home: "action", Work: "work", Favorite: "kept", Parked: "kept" };
export const roleIcon = (role: Role, kind: Kind): string =>
	role === "Home" ? icons.Home : role === "Work" ? icons.Work : role === "Parked" ? icons.Parking : kind === "Place" || isAddress(kind) ? icons.Star : ofKind[kind];
export const RoleDisc = (p: { role: Role; kind: Kind }) => <IconDisc icon={roleIcon(p.role, p.kind)} look={roleLook[p.role]} />;

// ----- buttons -----

/** One of the actions under a place's name. [described]: what it does, when its label only gives a figure. */
export function ActionButton(p: { icon: string; label: string; primary?: boolean; described?: string; onClick?: () => void; href?: string }) {
	const inside = () => (
		<>
			<Icon of={p.icon} size={22} />
			<span class="label">{p.label}</span>
		</>
	);
	return (
		<Show when={p.href} fallback={<button type="button" class="action tap" data-primary={p.primary ? "" : undefined} aria-label={p.described} onClick={() => p.onClick?.()}>{inside()}</button>}>
			{(href) => (
				<a class="action tap" data-primary={p.primary ? "" : undefined} aria-label={p.described} href={href()} {...away(href())}>
					{inside()}
				</a>
			)}
		</Show>
	);
}

/** A link that leads out of the app opens beside it. */
export const away = (href: string): { target?: string; rel?: string } => (href.startsWith("http") ? { target: "_blank", rel: "noopener noreferrer" } : {});

/** A full-width or inline button with words. */
export const WordButton = (p: { text: string; icon?: string; onClick: () => void; class?: string }) => (
	<button type="button" class={`word-button tap ${p.class ?? ""}`} onClick={() => p.onClick()}>
		<Show when={p.icon}>{(icon) => <Icon of={icon()} size={19} />}</Show>
		<span class="word-text">{p.text}</span>
	</button>
);

/** A choice that can be on or off. Drawn 40 pixels high, touched on 48. */
export const Choice = (p: { text: string; on: boolean; icon?: string; onClick: () => void; menu?: boolean; expanded?: boolean }) => (
	<button type="button" class="choice" aria-pressed={p.menu ? undefined : p.on} aria-haspopup={p.menu ? "menu" : undefined} aria-expanded={p.expanded} data-on={p.on ? "" : undefined} onClick={() => p.onClick()}>
		<span class="choice-face tap label">
			<Show when={p.icon}>{(icon) => <Icon of={icon()} size={17} />}</Show>
			<span>{p.text}</span>
		</span>
	</button>
);

/** In the signal of the theme, under a dark word: what one came for. */
export const GoButton = (p: { text: string; onClick: (event: MouseEvent) => void }) => (
	<button type="button" class="go heading tap" onClick={p.onClick}>
		{p.text}
	</button>
);

// ----- blocks and rows -----

/** The head of a block of the card. */
export const Heading = (p: { text: string; onClick?: () => void; children?: JSX.Element; class?: string }) => (
	<div class={`block-head ${p.class ?? ""}`}>
		<h2 class="heading">
			<Show when={p.onClick} fallback={<span class="clip">{p.text}</span>}>
				{(go) => (
					<button type="button" class="block-link tap" onClick={() => go()()}>
						<span class="clip">{p.text}</span>
						<Icon of={icons.Forward} size={16} class="soft" />
					</button>
				)}
			</Show>
		</h2>
		{p.children}
	</div>
);

/** What can be touched, as a whole: a button, a link, or nothing but a line. */
export function Row(p: { onClick?: (() => void) | undefined; href?: string | undefined; class: string; children: JSX.Element; label?: string; onContextMenu?: (e: MouseEvent) => void }) {
	return (
		<Switch fallback={<div class={p.class}>{p.children}</div>}>
			<Match when={p.href}>
				{(href) => (
					<a class={`${p.class} tap`} href={href()} {...away(href())} aria-label={p.label}>
						{p.children}
					</a>
				)}
			</Match>
			<Match when={p.onClick}>
				<button type="button" class={`${p.class} tap`} onClick={() => p.onClick?.()} onContextMenu={p.onContextMenu} aria-label={p.label}>
					{p.children}
				</button>
			</Match>
		</Switch>
	);
}

/** A line of a list: what it is, its name, what goes with it. */
export const ListRow = (p: { title: string; lead?: JSX.Element; under?: JSX.Element; trailing?: JSX.Element; onClick?: () => void; href?: string; beside?: JSX.Element; onContextMenu?: (e: MouseEvent) => void }) => (
	<div class="list-line">
		<Row class="list-row" onClick={p.onClick} href={p.href} onContextMenu={p.onContextMenu}>
			{p.lead}
			<span class="list-words">
				<span class="row clip-2">{p.title}</span>
				{p.under}
			</span>
			{p.trailing}
		</Row>
		{p.beside}
	</div>
);

/** The quiet second line of a list row. */
export const Under = (p: { children: JSX.Element; lines?: 2; late?: boolean }) => <span class={`small soft ${p.lines ? "clip-2" : "clip"}`} data-late={p.late ? "" : undefined}>{p.children}</span>;

export const Forward = () => <Icon of={icons.Forward} size={16} class="soft" />;

/** A hairline between rows, starting where their text does. */
export const Rule = (p: { from?: 16 | 46 | 56 | 70 | 72 | 96; through?: boolean }) => <div class="rule" data-from={p.from ?? 18} data-through={p.through ? "" : undefined} />;

/** A group of lines on a quiet ground. */
export const Group = (p: { children: JSX.Element; class?: string }) => <div class={`group ${p.class ?? ""}`}>{p.children}</div>;

/** The title of a panel with its close button, and what else goes there. */
export const TitleHead = (p: { title: string; under?: string | null; onClose: () => void; children?: JSX.Element }) => (
	<header class="title-head">
		<div class="title-words">
			<h1 class="title clip-2">{p.title}</h1>
			<Show when={p.under}>{(under) => <p class="body soft clip-2">{under()}</p>}</Show>
		</div>
		{p.children}
		<DiscButton icon={icons.Close} label={say("close")} onClick={() => p.onClose()} />
	</header>
);

/** A few figures side by side, each under its name. One may lead somewhere. */
export interface Cell {
	name: string;
	value: () => JSX.Element;
	onClick?: () => void;
}
export const Cells = (p: { of: Cell[] }) => (
	<Show when={p.of.length > 0}>
		<div class="cells">
			<For each={p.of}>
				{(cell) => (
					<Row class="cell" onClick={cell.onClick}>
						<span class="small soft">{cell.name}</span>
						<span class="cell-value strong">{cell.value()}</span>
					</Row>
				)}
			</For>
		</div>
	</Show>
);

/** What went wrong or what is missing, and what to do about it. */
export const Notice = (p: { text: string; icon?: string; action?: string | null; onAction?: () => void; class?: string }) => (
	<div class={`notice ${p.class ?? ""}`} role="status">
		<Icon of={p.icon ?? icons.Info} size={22} class="soft" />
		<p class="small notice-text">{p.text}</p>
		<Show when={p.action} fallback={<span class="notice-end" />}>
			{(action) => (
				<button type="button" class="notice-action label tap" onClick={() => p.onAction?.()}>
					{action()}
				</button>
			)}
		</Show>
	</div>
);

// ----- waiting -----

/** The shapes of rows that are on their way. */
export const WaitingRows = (p: { count: number }) => (
	<div class="waiting-rows" aria-hidden="true">
		<For each={Array.from({ length: p.count })}>
			{(_, i) => (
				<div class="waiting-row" data-odd={i() % 2 ? "" : undefined}>
					<span class="waiting waiting-disc" />
					<span class="waiting-words">
						<span class="waiting waiting-name" />
						<span class="waiting waiting-under" />
					</span>
				</div>
			)}
		</For>
	</div>
);

// ----- choices -----

export const Toggle = (p: { title: string; about?: string; on: boolean; onChange: (on: boolean) => void }) => (
	<button type="button" role="switch" aria-checked={p.on} class="toggle tap" onClick={() => p.onChange(!p.on)}>
		<span class="list-words">
			<span class="row">{p.title}</span>
			<Show when={p.about}>{(about) => <span class="small soft">{about()}</span>}</Show>
		</span>
		<span class="switch" aria-hidden="true" />
	</button>
);

/** One question with a few answers, side by side. The arrows go from one to the next, as among the buttons of a radio. */
export function Pick<T extends string | number>(p: { title: string; about?: string; options: [T, string][]; chosen: T; onPick: (value: T) => void }) {
	let track!: HTMLDivElement;
	return (
		<div class="pick">
			<p class="row">{p.title}</p>
			<Show when={p.about}>{(about) => <p class="small soft">{about()}</p>}</Show>
			<div class="pick-track" role="radiogroup" aria-label={p.title} ref={track} onKeyDown={(e) => arrows(e, track)}>
				<For each={p.options}>
					{([value, label]) => (
						<button type="button" role="radio" aria-checked={value === p.chosen} tabIndex={value === p.chosen ? 0 : -1} class="segment label tap" onClick={() => p.onPick(value)}>
							{label}
						</button>
					)}
				</For>
			</div>
		</div>
	);
}

/** Left and right between the buttons of a group. */
export function arrows(e: KeyboardEvent, group: HTMLElement): void {
	const step = e.key === "ArrowRight" || e.key === "ArrowDown" ? 1 : e.key === "ArrowLeft" || e.key === "ArrowUp" ? -1 : 0;
	if (step === 0) return;
	const all = [...group.querySelectorAll<HTMLElement>("[role=radio]:not(:disabled)")];
	const next = all[(all.indexOf(document.activeElement as HTMLElement) + step + all.length) % all.length];
	e.preventDefault();
	e.stopPropagation();
	next?.focus();
	next?.click();
}

// ----- lines of public transport -----

/**
 * The badge of a line, in the colors of its network; without any, in the other color of the theme and what the theme
 * writes on it, as on the map.
 */
export function LineBadge(p: { line: string | null; kind: Kind | null; color: string | null; textColor: string | null; small?: boolean }) {
	// Some networks publish no text color, or one that cannot be read on the line's own.
	const ink = () => (p.color === null ? undefined : inkOn(p.color, p.textColor));
	// An edge where the badge would vanish in the card.
	const faint = () => contrast(p.color ?? shades().other, shades().line) < 1.3;
	return (
		<span class="badge" data-small={p.small ? "" : undefined} data-plain={p.color === null ? "" : undefined} data-faint={faint() ? "" : undefined} style={{ "--ground": p.color ?? undefined, "--ink": ink() }}>
			<Show when={p.kind && (p.line === null || p.line.length > 3) ? p.kind : null}>{(kind) => <Icon of={ofKind[kind()]} size={p.small ? 13 : 16} />}</Show>
			<Show when={p.line}>{(line) => <span class="clip">{line()}</span>}</Show>
		</span>
	);
}

import { createMemo, createSignal, For, Show } from "solid-js";
import * as icons from "../../shared/generated/icons.ts";
import { type Critic, CRITICS, type Review } from "../data/reviews.ts";
import { askAgain } from "../model/places.ts";
import { opinionsOf, type PlacePanel, ratingOf } from "../panels.ts";
import { count, failureText, format, locale, say, small } from "../words.ts";
import { away, Group, Heading, Icon, Rule } from "./components.tsx";

/** Five stars, filled up to [rating], to the exact fraction of the row. */
function Stars(p: { rating: number; size: 13 | 16 }) {
	const five = () => <For each={[1, 2, 3, 4, 5]}>{() => <Icon of={icons.Star} size={p.size} />}</For>;
	return (
		<span class="stars" role="img" aria-label={`${format().decimal(p.rating, 1)} / 5`}>
			<span class="stars-empty">{five()}</span>
			<span class="stars-full" style={{ width: `${(p.rating / 5) * 100}%` }}>
				{five()}
			</span>
		</span>
	);
}

/** What visitors think, whatever site they wrote on: one rating, how it is made up, then their words (ui/ReviewsUi.kt). */
export function ReviewsBlock(p: { of: PlacePanel }) {
	const [all, setAll] = createSignal(false);
	const opinions = createMemo(() => opinionsOf(p.of));
	const rating = createMemo(() => ratingOf(p.of));
	const busy = () => Object.values(p.of.opinions).some((o) => o.state === "busy");
	const unread = () => CRITICS.filter((c) => p.of.unread[c]);
	const stars = createMemo(() => {
		const out: Record<number, number> = {};
		for (const o of opinions()) for (const [n, many] of Object.entries(o.stars)) out[Number(n)] = (out[Number(n)] ?? 0) + many;
		return Object.keys(out).length > 0 ? out : null;
	});
	const parts = () => opinions().flatMap((o) => o.parts).map(([name, r]) => `${name}\u00a0${format().decimal(r, 1)}`).join(" · ");
	const written = createMemo(() => Object.values(p.of.reviews).flat().sort((a, b) => (b.date ?? 0) - (a.date ?? 0)));
	return (
		<Show when={rating() || busy() || unread().length > 0}>
			<Heading text={say("reviews")} class="reviews-head" />
			<Group class="reviews">
				<Show when={!rating() && busy()}>
					<div class="reviews-waiting" aria-hidden="true">
						<span class="waiting reviews-waiting-number" />
						<span class="reviews-waiting-bars">
							<span class="waiting" />
							<span class="waiting" />
							<span class="waiting" />
						</span>
					</div>
				</Show>
				<Show when={rating()}>
					{(r) => (
						<>
							<div class="reviews-sum">
								<div>
									<p class="number">{format().decimal(r().rating, 1)}</p>
									<Stars rating={r().rating} size={16} />
									<p class="small soft reviews-count">{count("reviews_count", r().count, format().count(r().count))}</p>
								</div>
								<Show when={stars()}>{(s) => <Breakdown of={s()} />}</Show>
							</div>
							<Show when={parts()}>
								<p class="reviews-parts small soft">{parts()}</p>
							</Show>
							<Rule from={16} through />
							<div class="critics">
								<For each={opinions()}>
									{(o) => (
										<a class="critic label tap" href={o.url ?? undefined} {...away(o.url ?? "")} title={say("open_site", o.critic)}>
											<span class="clip">
												{o.critic} {o.rating === null ? "" : format().decimal(o.rating, 1)}
											</span>
											<Icon of={icons.Open} size={15} class="soft" label={say("open_site", o.critic)} />
										</a>
									)}
								</For>
							</div>
						</>
					)}
				</Show>
				<Show when={!busy() && unread().length > 0}>
					<Show when={rating()}>
						<Rule from={16} through />
					</Show>
					<Unread of={p.of} critics={unread()} />
				</Show>
			</Group>
			<For each={all() ? written() : written().slice(0, 3)}>
				{(r, i) => (
					<>
						<Show when={i() > 0}>
							<Rule />
						</Show>
						<ReviewRow of={r} />
					</>
				)}
			</For>
			<Show when={written().length > 3}>
				<button type="button" class="more-row label tap" aria-expanded={all()} onClick={() => setAll(!all())}>
					{all() ? say("less") : say("see_all", written().length)}
				</button>
			</Show>
		</Show>
	);
}

/** The sites that gave no answer, and why: without it, a fault would look like a place nobody wrote about. */
function Unread(p: { of: PlacePanel; critics: Critic[] }) {
	const again = () => p.critics.some((c) => p.of.unread[c] !== "OverAllowance" && p.of.unread[c] !== "OverDay");
	return (
		<div class="unread">
			<div class="unread-words">
				<For each={p.critics}>
					{(critic) => {
						const why = () => p.of.unread[critic];
						return <p class="small soft">{why() === "OverAllowance" ? say("critic_spent", critic) : why() ? say("critic_failed", critic, small(failureText(why()!))) : ""}</p>;
					}}
				</For>
			</div>
			<Show when={again()}>
				<button type="button" class="notice-action label tap" onClick={() => askAgain(p.of)}>
					{say("retry")}
				</button>
			</Show>
		</div>
	);
}

/** How many gave each number of stars. */
function Breakdown(p: { of: Record<number, number> }) {
	const most = () => Math.max(1, ...Object.values(p.of));
	return (
		<ul class="breakdown">
			<For each={[5, 4, 3, 2, 1]}>
				{(n) => (
					<li class="small soft" aria-label={`${n} / 5 : ${p.of[n] ?? 0}`}>
						<span class="breakdown-stars">{n}</span>
						<span class="breakdown-track">
							<span class="breakdown-bar" style={{ width: `${Math.max(0.012, (p.of[n] ?? 0) / most()) * 100}%` }} />
						</span>
						<span class="breakdown-count">{format().count(p.of[n] ?? 0)}</span>
					</li>
				)}
			</For>
		</ul>
	);
}

function ReviewRow(p: { of: Review }) {
	const date = () => (p.of.date === null ? null : new Intl.DateTimeFormat(locale(), { dateStyle: "medium" }).format(p.of.date));
	return (
		<a class="review tap" href={p.of.url ?? undefined} {...away(p.of.url ?? "")}>
			<span class="review-head">
				<span class="label clip review-author">{p.of.author ?? p.of.critic}</span>
				<Stars rating={p.of.rating} size={13} />
			</span>
			<span class="small soft review-line">{[date(), p.of.critic].filter(Boolean).join(" · ")}</span>
			<Show when={p.of.title}>{(title) => <span class="row review-title">{title()}</span>}</Show>
			<span class="body review-text">{p.of.text}</span>
		</a>
	);
}

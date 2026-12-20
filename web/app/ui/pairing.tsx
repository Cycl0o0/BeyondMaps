import "./pairing.css";
import { createMemo, createSignal, Match, onCleanup, Show, Switch } from "solid-js";
import * as icons from "../../shared/generated/icons.ts";
import { qr, qrPath } from "../../shared/qr.ts";
import { copy } from "../model/links.ts";
import { back } from "../model/stack.ts";
import { confirm, GUESSES, hideCode, pairing, pairingTrouble, showCode, syncPairing, unpair } from "../state/pairing.ts";
import { failureText, locale, say, type Text } from "../words.ts";
import { IconDisc, ListRow, Notice, TitleHead, Under, WordButton } from "./components.tsx";
import { Dialog, DialogButton } from "./menu.tsx";

/** This browser and the phone: the code the app reads, the digits it then shows, and what the two share (ui/PairingUi.kt). */

export const PairingHead = () => <TitleHead title={say("your_phone")} onClose={back} />;

/** The code, as a picture. Too long an address for one leaves the button that copies it. */
function Code(p: { of: string }) {
	const drawn = createMemo(() => {
		try {
			return qrPath(qr(p.of));
		} catch {
			return null;
		}
	});
	return (
		<Show when={drawn()}>
			{(code) => (
				<svg class="pair-code" viewBox={`0 0 ${code().size} ${code().size}`} role="img" aria-label={say("pair_code")} shape-rendering="crispEdges">
					<path d={code().d} />
				</svg>
			)}
		</Show>
	);
}

/** The four digits the phone shows. Typed whole, they are tried at once. */
function Digits(p: { left: number }) {
	let field!: HTMLInputElement;
	const [busy, setBusy] = createSignal(false);
	const typed = async () => {
		field.value = field.value.replace(/\D/g, "").slice(0, 4);
		if (field.value.length < 4 || busy()) return;
		setBusy(true);
		await confirm(field.value);
		setBusy(false);
		// Still asked for: those were not the digits.
		if (pairing().is === "met") {
			field.value = "";
			field.focus();
		}
	};
	return (
		<>
			<label class="pair-digits">
				<span class="label">{say("pair_digits")}</span>
				<input ref={(box) => ((field = box), queueMicrotask(() => box.focus()))} type="text" inputmode="numeric" autocomplete="off" maxlength="4" pattern="[0-9]{4}" disabled={busy()} aria-describedby="pair-why" onInput={() => void typed()} />
			</label>
			<Show when={p.left < GUESSES}>
				<p class="yours-text small pair-wrong" role="alert">
					{say("pair_digits_wrong", p.left)}
				</p>
			</Show>
			<p class="yours-text small soft" id="pair-why">
				{say("pair_digits_why")}
			</p>
		</>
	);
}

const OVER: Record<"late" | "key" | "digits" | "browser", Text> = { late: "pair_late", key: "pair_unsafe", digits: "pair_digits_over", browser: "pair_no_key" };

export function PairingBody() {
	// A code that is left is a code the site forgets.
	onCleanup(hideCode);
	const [asking, setAsking] = createSignal(false);
	const day = (at: number) => new Intl.DateTimeFormat(locale(), { dateStyle: "medium" }).format(at);
	const trouble = () => {
		const why = pairingTrouble();
		return why === null ? null : why === "Full" ? say("pair_full") : why === "TooMany" ? say("pair_too_many") : failureText(why);
	};
	const state = pairing;
	return (
		<>
			<Switch>
				<Match when={state().is === "none" || state().is === "over"}>
					<Show when={state().is === "over" ? state() : null} fallback={<p class="pair-text body">{say("pair_intro")}</p>}>
						{(over) => <Notice class="notice-first" text={say(OVER[(over() as { why: keyof typeof OVER }).why])} icon={icons.Warning} />}
					</Show>
					<div class="yours-buttons">
						<WordButton text={say(state().is === "over" ? "pair_again" : "pair_show")} icon={icons.Device} onClick={() => void showCode()} />
					</div>
					<Show when={trouble()}>{(text) => <Notice text={text()} icon={icons.Offline} />}</Show>
					<p class="yours-text small soft">{say("pair_privacy")}</p>
				</Match>
				<Match when={state().is === "offered" ? (state() as { link: string }) : null}>
					{(offered) => (
						<>
							<Code of={offered().link} />
							<ol class="pair-steps body">
								<li>{say("pair_step_open")}</li>
								<li>{say("pair_step_yours", say("yours"), say("pair_browser"))}</li>
								<li>{say("pair_step_scan")}</li>
							</ol>
							<p class="yours-text small soft">{say("pair_lasts")}</p>
							<div class="yours-buttons">
								<WordButton text={say("pair_copy")} icon={icons.Copy} onClick={() => void copy(offered().link)} />
								<WordButton text={say("pair_hide")} onClick={hideCode} />
							</div>
						</>
					)}
				</Match>
				<Match when={state().is === "met" ? (state() as { phone: string | null; left: number }) : null}>
					{(met) => (
						<>
							<p class="pair-text body">{met().phone ? say("pair_met", met().phone) : say("pair_met_unnamed")}</p>
							<Digits left={met().left} />
							<div class="yours-buttons">
								<WordButton text={say("cancel")} onClick={hideCode} />
							</div>
						</>
					)}
				</Match>
				<Match when={state().is === "linked" ? (state() as { phone: string | null; since: number }) : null}>
					{(tied) => (
						<>
							<ListRow
								title={tied().phone ?? say("your_phone")}
								lead={<IconDisc icon={icons.Device2} look="action" />}
								under={<Under>{say("pair_since", day(tied().since))}</Under>}
								trailing={<button type="button" class="row-word label tap" onClick={() => setAsking(true)}>{say("unlink")}</button>}
							/>
							<Show when={trouble()}>{(text) => <Notice text={text()} icon={icons.Offline} action={say("retry")} onAction={() => void syncPairing()} />}</Show>
							<p class="pair-text body">{say("pair_does")}</p>
							<p class="yours-text small soft">{say("pair_privacy")}</p>
						</>
					)}
				</Match>
			</Switch>
			<Show when={asking()}>
				<Dialog
					title={say("unlink")}
					onClose={() => setAsking(false)}
					actions={
						<>
							<DialogButton text={say("cancel")} onClick={() => setAsking(false)} />
							<DialogButton
								text={say("unlink")}
								grave
								onClick={() => {
									void unpair();
									setAsking(false);
								}}
							/>
						</>
					}
				>
					<p class="body dialog-text">{say("pair_unlink_sure")}</p>
				</Dialog>
			</Show>
		</>
	);
}

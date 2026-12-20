import { createSignal } from "solid-js";
import { DETENTS, type Detent } from "../panels.ts";

/** A spring like the app's: it settles in about a third of a second, and barely passes its end. */
const DAMPING = 0.88;
const STIFFNESS = 420;
/** Pixels per second from which letting go throws the card. */
const THROW = 900;

const still = () => matchMedia("(prefers-reduced-motion: reduce)").matches;

/** The card over the map: how much of it shows, and where it is going (ui/Card.kt). */
export class CardState {
	private readonly signals = { height: createSignal(0), target: createSignal<Detent>("Half"), head: createSignal(0), full: createSignal(0), wide: createSignal(false) };
	private moving = 0;

	/** Height shown, in pixels. */
	get height(): number {
		return this.signals.height[0]();
	}
	/** Where the card is, or is going. */
	get target(): Detent {
		return this.signals.target[0]();
	}
	/** The height of its head, which always shows. */
	get head(): number {
		return this.signals.head[0]();
	}
	get full(): number {
		return this.signals.full[0]();
	}
	/** Beside the map rather than over it. */
	get wide(): boolean {
		return this.signals.wide[0]();
	}

	/** Height at a detent. Beside the map the card is whole or folded. */
	at(detent: Detent): number {
		if (detent === "Peek") return Math.min(this.head, this.full);
		if (detent === "Full" || this.wide) return this.full;
		return Math.max(this.full * 0.53, this.head);
	}

	settle(detent: Detent, velocity = 0): void {
		this.signals.target[1](detent);
		this.animate(this.at(detent), velocity);
	}

	private animate(to: number, velocity: number): void {
		const turn = ++this.moving;
		const from = this.height;
		if (from === 0 || still()) {
			this.signals.height[1](to);
			return;
		}
		const w = Math.sqrt(STIFFNESS);
		const wd = w * Math.sqrt(1 - DAMPING * DAMPING);
		const a = from - to;
		const b = (velocity + DAMPING * w * a) / wd;
		const began = performance.now();
		const step = () => {
			if (turn !== this.moving) return;
			const t = (performance.now() - began) / 1000;
			const decay = Math.exp(-DAMPING * w * t);
			const x = decay * (a * Math.cos(wd * t) + b * Math.sin(wd * t));
			const done = decay * (Math.abs(a) + Math.abs(b)) < 0.4;
			this.signals.height[1](done ? to : to + x);
			if (!done) requestAnimationFrame(step);
		};
		step();
	}

	/** The sizes changed: it stays at its detent. */
	measure(sizes: { full?: number; head?: number; wide?: boolean }): void {
		const shown = this.height;
		const room = sizes.full !== undefined && sizes.full !== this.full;
		if (sizes.wide !== undefined) this.signals.wide[1](sizes.wide);
		if (sizes.full !== undefined) this.signals.full[1](sizes.full);
		if (sizes.head !== undefined) this.signals.head[1](sizes.head);
		if (this.full <= 0) return;
		const to = this.at(this.target);
		// The window was resized: it follows without playing.
		if (shown === 0 || room) {
			this.moving++;
			this.signals.height[1](to);
		} else if (Math.abs(shown - to) > 1) this.animate(to, 0);
	}

	/** Follows a finger; returns how much of [delta] it took. Downwards is positive. */
	drag(delta: number): number {
		this.moving++;
		const before = this.height;
		this.signals.height[1](Math.min(this.full, Math.max(this.at("Peek"), before - delta)));
		return before - this.height;
	}

	/** Let go at [velocity] pixels per second, downwards positive: goes on to where it was thrown, or to the nearest stop. */
	release(velocity: number): void {
		const stops = DETENTS.filter((d) => !this.wide || d !== "Half");
		const here = this.height;
		const next =
			velocity < -THROW
				? (stops.find((d) => this.at(d) > here + 1) ?? "Full")
				: velocity > THROW
					? (stops.findLast((d) => this.at(d) < here - 1) ?? "Peek")
					: stops.reduce((a, b) => (Math.abs(this.at(b) - here) < Math.abs(this.at(a) - here) ? b : a));
		this.settle(next, -velocity);
	}

	/** A touch on the handle: the next height, round. */
	next(): void {
		this.settle(this.target === "Peek" ? "Half" : this.target === "Half" && !this.wide ? "Full" : "Peek");
	}
}

export const card = new CardState();

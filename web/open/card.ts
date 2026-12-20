/**
 * The card over the map (ui/Card.kt): at the bottom of a narrow window, at the left of a wide one. As tall as what it
 * says, half of the window when that would hide the map, or folded to its head. It goes from one to the other, and
 * follows what it says, on the app's spring.
 */

const STIFFNESS = 420;
const DAMPING = 2 * 0.88 * Math.sqrt(STIFFNESS);
/** The bar of the handle, above the head. */
const BAR = 18;
/** Of the height of a narrow window: what the card may take before it opens by half first, and how much it takes then. */
const MOST = 0.74;
const HALF = 0.56;

type Detent = "peek" | "half" | "full";

export interface CardParts {
	card: HTMLElement;
	handle: HTMLButtonElement;
	/** What stays when the card is folded. */
	head: HTMLElement;
	/** What scrolls when the window is too small for it, what is in it, and the room left under that. */
	body: HTMLElement;
	content: HTMLElement;
	foot: HTMLElement;
}

export class Card {
	#parts: CardParts;
	#onRest: (height: number) => void;
	#calm = matchMedia("(prefers-reduced-motion: reduce)");
	#wide = matchMedia("(min-width: 600px)");
	#at: Detent = "half";
	#height = 0;
	#velocity = 0;
	#frame = 0;
	#last = 0;
	#held: { id: number; from: number; y: number; at: number; speed: number; moved: boolean } | null = null;
	/** The card was just pulled: the click that ends the gesture is not one. */
	#pulled = false;

	/** [onRest] is told the height the card has, or is going to: the map keeps its center in what is left. */
	constructor(parts: CardParts, onRest: (height: number) => void) {
		this.#parts = parts;
		this.#onRest = onRest;
		const { card, head, content, handle } = parts;
		const measured = new ResizeObserver(() => this.#settle());
		measured.observe(head);
		measured.observe(content);
		addEventListener("resize", () => this.#settle());
		handle.addEventListener("click", () => {
			this.#at = this.#at === "peek" ? "half" : this.#at === "half" && this.#height < this.#full - 1 ? "full" : "peek";
			this.#settle();
		});
		card.addEventListener("pointerdown", (event) => this.#press(event));
		card.addEventListener("pointermove", (event) => this.#pull(event));
		card.addEventListener("pointerup", (event) => this.#release(event));
		card.addEventListener("pointercancel", (event) => this.#release(event));
		card.addEventListener(
			"click",
			(event) => {
				if (this.#pulled) {
					event.preventDefault();
					event.stopPropagation();
				}
			},
			true,
		);
	}

	get #full(): number {
		const { card, head, content } = this.#parts;
		return Math.min(BAR + head.offsetHeight + content.offsetHeight, Number.parseFloat(getComputedStyle(card).maxHeight) || innerHeight);
	}

	get #peek(): number {
		return Math.min(this.#full, BAR + this.#parts.head.offsetHeight + this.#parts.foot.offsetHeight);
	}

	get #half(): number {
		const full = this.#full;
		return this.#wide.matches || full <= innerHeight * MOST ? full : Math.max(this.#peek, innerHeight * HALF);
	}

	get #target(): number {
		return this.#at === "peek" ? this.#peek : this.#at === "half" ? this.#half : this.#full;
	}

	/** Goes to the height it should have: what it says has changed, or the window, or the person folded it. */
	#settle(): void {
		const { card, head, body, content, handle } = this.#parts;
		const target = this.#target;
		const folded = this.#at === "peek";
		handle.setAttribute("aria-expanded", String(!folded));
		// Folded, what is hidden is not to be reached with the keyboard either.
		body.inert = folded;
		card.toggleAttribute("data-folded", folded);
		// By half, a finger opens the card before it scrolls what is in it.
		card.toggleAttribute("data-scrolls", !folded && (this.#wide.matches || target > this.#full - 1) && BAR + head.offsetHeight + content.offsetHeight > target + 1);
		this.#onRest(target);
		if (this.#held?.moved) {
			return;
		}
		if (this.#height === 0 || this.#calm.matches) {
			this.#stop();
			this.#show(target);
		} else if (this.#frame === 0) {
			this.#last = performance.now();
			this.#frame = requestAnimationFrame((now) => this.#step(now));
		}
	}

	#stop(): void {
		cancelAnimationFrame(this.#frame);
		this.#frame = 0;
		this.#velocity = 0;
	}

	#show(height: number): void {
		this.#height = height;
		this.#parts.card.style.height = `${height}px`;
	}

	#step(now: number): void {
		const target = this.#target;
		let left = Math.min(0.064, Math.max(0, now - this.#last) / 1000);
		this.#last = now;
		let height = this.#height;
		// In steps short enough for the spring, whatever the pace of the screen.
		while (left > 0) {
			const dt = Math.min(left, 1 / 240);
			this.#velocity += (STIFFNESS * (target - height) - DAMPING * this.#velocity) * dt;
			height += this.#velocity * dt;
			left -= dt;
		}
		if (Math.abs(target - height) < 0.4 && Math.abs(this.#velocity) < 8) {
			this.#stop();
			this.#show(target);
			return;
		}
		this.#show(height);
		this.#frame = requestAnimationFrame((next) => this.#step(next));
	}

	// ----- pulled with a finger -----

	#press(event: PointerEvent): void {
		const { card, body, handle } = this.#parts;
		const target = event.target as Node;
		// A mouse selects text: it pulls the card by its handle only. And what scrolls is scrolled.
		if (event.button !== 0 || this.#wide.matches || (event.pointerType === "mouse" && !handle.contains(target)) || (card.hasAttribute("data-scrolls") && body.contains(target))) {
			return;
		}
		this.#held = { id: event.pointerId, from: event.clientY, y: event.clientY, at: event.timeStamp, speed: 0, moved: false };
	}

	#pull(event: PointerEvent): void {
		const held = this.#held;
		if (held === null || event.pointerId !== held.id) {
			return;
		}
		if (!held.moved) {
			if (Math.abs(event.clientY - held.from) < 6) {
				return;
			}
			held.moved = true;
			this.#stop();
			this.#parts.card.setPointerCapture(held.id);
		}
		const by = event.clientY - held.y;
		const ms = event.timeStamp - held.at;
		if (ms > 0) {
			held.speed = 0.6 * ((by / ms) * 1000) + 0.4 * held.speed;
		}
		held.y = event.clientY;
		held.at = event.timeStamp;
		this.#show(Math.min(this.#full, Math.max(this.#peek, this.#height - by)));
	}

	#release(event: PointerEvent): void {
		const held = this.#held;
		if (held === null || event.pointerId !== held.id) {
			return;
		}
		this.#held = null;
		if (!held.moved) {
			return;
		}
		this.#pulled = true;
		setTimeout(() => {
			this.#pulled = false;
		}, 50);
		// A flick goes to the next height that way; else it is the nearest.
		const speed = event.timeStamp - held.at > 80 ? 0 : held.speed;
		const heights: [Detent, number][] = [["peek", this.#peek], ["half", this.#half], ["full", this.#full]];
		this.#at =
			speed < -500
				? (heights.find(([, height]) => height > this.#height + 1)?.[0] ?? "full")
				: speed > 500
					? (heights.findLast(([, height]) => height < this.#height - 1)?.[0] ?? "peek")
					: heights.reduce((best, one) => (Math.abs(one[1] - this.#height) < Math.abs(best[1] - this.#height) ? one : best))[0];
		this.#velocity = -speed;
		this.#settle();
	}
}

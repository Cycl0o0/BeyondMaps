import { createSignal, createUniqueId, For, type JSX, onCleanup, Show } from "solid-js";
import * as icons from "../../shared/generated/icons.ts";
import { Icon } from "./components.tsx";

/** One line of a menu. [on]: it is chosen, and the menu stays open for others. */
export interface MenuItem {
	text: string;
	icon?: string;
	on?: boolean;
	onClick: () => void;
}

/** What opens a menu is drawn by the caller, which is told how to open it and whether it is. */
export function Menu(p: { items: MenuItem[]; button: (open: () => void, isOpen: () => boolean) => JSX.Element; end?: boolean }) {
	const id = createUniqueId();
	const [open, setOpen] = createSignal(false);
	let place!: HTMLSpanElement;
	let list!: HTMLDivElement;
	const lay = () => {
		const box = place.getBoundingClientRect();
		const width = list.offsetWidth;
		const height = list.offsetHeight;
		const left = p.end ? box.right - width : box.left;
		// Under its button, or over it when there is no room.
		const under = box.bottom + height + 8 <= innerHeight;
		list.style.left = `${Math.max(8, Math.min(innerWidth - width - 8, left))}px`;
		list.style.top = `${Math.max(8, under ? box.bottom : box.top - height)}px`;
	};
	const show = () => {
		list.showPopover();
		lay();
		const all = list.querySelectorAll<HTMLElement>("button");
		([...all].find((b) => b.getAttribute("aria-checked") === "true") ?? all[0])?.focus({ preventScroll: true });
	};
	const keys = (e: KeyboardEvent) => {
		const all = [...list.querySelectorAll<HTMLElement>("button")];
		const at = all.indexOf(document.activeElement as HTMLElement);
		const to = e.key === "ArrowDown" ? at + 1 : e.key === "ArrowUp" ? at - 1 : e.key === "Home" ? 0 : e.key === "End" ? all.length - 1 : null;
		if (to === null) return;
		e.preventDefault();
		all[(to + all.length) % all.length]?.focus();
	};
	const close = () => list.matches(":popover-open") && list.hidePopover();
	addEventListener("resize", close);
	onCleanup(() => removeEventListener("resize", close));
	return (
		<span class="menu-place" ref={place}>
			{p.button(show, open)}
			<div
				ref={list}
				id={id}
				class="menu"
				popover="auto"
				role="menu"
				onKeyDown={keys}
				onToggle={(e) => {
					const now = (e as unknown as ToggleEvent).newState === "open";
					setOpen(now);
					// The keyboard goes back to what opened it.
					if (!now && (document.activeElement === document.body || list.contains(document.activeElement))) place.querySelector<HTMLElement>("button")?.focus({ preventScroll: true });
				}}
			>
				<For each={p.items}>
					{(item) => (
						<button
							type="button"
							class="menu-item label tap"
							role={item.on === undefined ? "menuitem" : "menuitemcheckbox"}
							aria-checked={item.on}
							onClick={() => {
								if (item.on === undefined) close();
								item.onClick();
							}}
						>
							<Show when={item.icon}>{(icon) => <Icon of={icon()} size={19} />}</Show>
							<span class="menu-text">{item.text}</span>
							<Show when={item.on}>
								<Icon of={icons.Check} size={18} class="menu-check" />
							</Show>
						</button>
					)}
				</For>
			</div>
		</span>
	);
}

/** A question over everything else. Escape, or a touch beside it, leaves it. */
export function Dialog(p: { title: string; onClose: () => void; children: JSX.Element; actions: JSX.Element }) {
	const id = createUniqueId();
	return (
		<dialog
			class="dialog"
			aria-labelledby={id}
			ref={(box) => queueMicrotask(() => box.showModal())}
			onClose={() => p.onClose()}
			onClick={(e) => e.target === e.currentTarget && e.currentTarget.close()}
		>
			<div class="dialog-inside">
				<h2 class="heading" id={id}>
					{p.title}
				</h2>
				{p.children}
				<div class="dialog-actions">{p.actions}</div>
			</div>
		</dialog>
	);
}

/** A word at the foot of a question. */
export const DialogButton = (p: { text: string; onClick: () => void; grave?: boolean }) => (
	<button type="button" class="dialog-button label tap" data-grave={p.grave ? "" : undefined} onClick={() => p.onClick()}>
		{p.text}
	</button>
);

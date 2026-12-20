// An invitation to share through this site, for the phone of someone else: it is handed over to the app there. The key
// it carries stays after the `#`, where browsers keep it to themselves.
import * as icons from "../shared/generated/icons.ts";
import { encodeInvite, parseInvite } from "../shared/protocol.ts";
import { languageOf, wordsIn } from "./words.ts";

const language = languageOf(navigator.languages);
const words = wordsIn(language).join;
const dark = matchMedia("(prefers-color-scheme: dark)");

function dress(): void {
	document.documentElement.dataset.theme = dark.matches ? "dark" : "light";
}

function element<T extends HTMLElement>(id: string): T {
	return document.getElementById(id) as T;
}

function button(id: string, icon: string, label: string): void {
	element(id).querySelector("path")!.setAttribute("d", icon);
	element(id).querySelector("span")!.textContent = label;
}

dress();
dark.addEventListener("change", dress);
document.documentElement.lang = language;

const invite = parseInvite(location.hash);
// One for another site does not belong here: it would have this page vouch for it.
if (invite && invite.server === location.origin) {
	const link = `${location.origin}${location.pathname}#${encodeInvite(invite)}`;
	element("title").textContent = words.title(invite.name);
	element("about").textContent = words.about(location.host);
	element("actions").hidden = element("steps").hidden = element("secret").hidden = false;
	button("open", icons.Open, words.open);
	button("copy", icons.Copy, words.copy);
	element<HTMLAnchorElement>("open").href = `beyondmaps://join?c=${encodeInvite(invite)}`;
	element("steps").append(
		...words.steps.map((step) => {
			const li = document.createElement("li");
			const text = document.createElement("span");
			text.textContent = step;
			li.append(text);
			return li;
		}),
	);
	element("secret").textContent = words.secret;
	element("copy").addEventListener("click", () => {
		void navigator.clipboard.writeText(link).then(() => {
			button("copy", icons.Check, words.copied);
			element("announcer").textContent = words.copied;
			setTimeout(() => button("copy", icons.Copy, words.copy), 2_000);
		});
	});
} else {
	element("title").textContent = words.broken[0]!;
	element("about").textContent = words.broken[1]!;
}
document.title = `${element("title").textContent} · BeyondMaps`;
addEventListener("hashchange", () => location.reload());

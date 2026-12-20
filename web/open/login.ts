// The page that asks for the password. It is worked into two keys here, in the browser: one opens the session, the
// other never leaves. The password itself goes nowhere.
import "./login.css";
import { type Account, derivePassword, importVaultKey } from "../shared/account.ts";
import { keepVaultKey } from "../shared/vault-key.ts";

const french = navigator.languages.find((l) => /^(fr|en)/i.test(l))?.toLowerCase().startsWith("fr") ?? false;
const words = french
	? {
			field: "Mot de passe",
			go: "Ouvrir",
			busy: "Vérification…",
			wrong: "Ce n’est pas le bon mot de passe.",
			wait: (s: number) => `Trop d’essais. Réessaie dans ${s} s.`,
			offline: "Pas de connexion.",
			none: "Aucun mot de passe n’est encore choisi. Sur l’ordinateur : npm run password",
			broken: "Ce navigateur ne sait pas ouvrir BeyondMaps. Essaie avec un navigateur à jour.",
		}
	: {
			field: "Password",
			go: "Open",
			busy: "Checking…",
			wrong: "That is not the password.",
			wait: (s: number) => `Too many tries. Try again in ${s} s.`,
			offline: "No connection.",
			none: "No password has been chosen yet. On the computer: npm run password",
			broken: "This browser cannot open BeyondMaps. Try an up-to-date one.",
		};

const field = document.getElementById("password") as HTMLInputElement;
const go = document.getElementById("go") as HTMLButtonElement;
const said = document.getElementById("said")!;

document.documentElement.lang = french ? "fr" : "en";
document.documentElement.dataset.theme = theme();
document.getElementById("label")!.textContent = words.field;
field.placeholder = words.field;
go.textContent = words.go;

/** As the app was last set in this browser, else as the system is. */
function theme(): string {
	const set = localStorage.getItem("theme");
	return set === "Light" ? "light" : set === "Dark" ? "dark" : matchMedia("(prefers-color-scheme: dark)").matches ? "dark" : "light";
}

function say(text: string, wrong = false): void {
	said.textContent = text;
	said.toggleAttribute("data-wrong", wrong);
}

let ticking = 0;

/** Too many tries: counts the seconds down, then lets one try again. */
function rest(seconds: number): void {
	clearInterval(ticking);
	let left = seconds;
	go.disabled = true;
	say(words.wait(left), true);
	ticking = window.setInterval(() => {
		left -= 1;
		if (left > 0) {
			say(words.wait(left), true);
			return;
		}
		clearInterval(ticking);
		go.disabled = false;
		say("");
		field.focus();
	}, 1000);
}

async function enter(): Promise<void> {
	const password = field.value;
	if (password === "") {
		field.focus();
		return;
	}
	go.disabled = true;
	go.textContent = words.busy;
	go.style.setProperty("--time", `${localStorage.getItem("work") ?? 700}ms`);
	go.setAttribute("aria-busy", "true");
	say("");
	try {
		const known = await fetch("/api/v1/account");
		if (known.status === 503) {
			say(words.none, true);
			return;
		}
		const account = (await known.json()) as Account;
		const started = performance.now();
		const keys = await derivePassword(password, account);
		localStorage.setItem("work", String(Math.round(performance.now() - started + 150)));
		const answer = await fetch("/api/v1/session", { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ proof: keys.proof }) });
		if (answer.ok) {
			await keepVaultKey(await importVaultKey(keys.vaultKey));
			keys.vaultKey.fill(0);
			field.value = "";
			// The app is at the same address, for who may see it; a link asked for before the password is kept.
			location.reload();
			return;
		}
		if (answer.status === 429) {
			rest(Number(answer.headers.get("Retry-After") ?? 10));
			return;
		}
		say(answer.status === 401 ? words.wrong : words.offline, true);
		field.select();
	} catch {
		say(navigator.onLine ? words.broken : words.offline, true);
	} finally {
		go.removeAttribute("aria-busy");
		go.textContent = words.go;
		if (!ticking) {
			go.disabled = false;
		}
	}
}

document.getElementById("form")!.addEventListener("submit", (event) => {
	event.preventDefault();
	if (!go.disabled) {
		void enter();
	}
});

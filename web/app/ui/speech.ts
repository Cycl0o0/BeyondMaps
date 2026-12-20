import { createSignal } from "solid-js";
import { locale } from "../words.ts";

/** What browsers that can listen offer under one of two names; the types of TypeScript leave it out. */
interface Recognition extends EventTarget {
	lang: string;
	interimResults: boolean;
	start(): void;
	stop(): void;
	onresult: ((e: { results: { 0: { 0: { transcript: string } } } }) => void) | null;
	onend: (() => void) | null;
}
const offered = globalThis as unknown as { SpeechRecognition?: new () => Recognition; webkitSpeechRecognition?: new () => Recognition };
const Listener = offered.SpeechRecognition ?? offered.webkitSpeechRecognition;

const [listening, setListening] = createSignal(false);
export { listening };

let current: Recognition | null = null;

/** Listens to one sentence, and hands over its text; touched again, it stops. Null where the browser cannot. */
export const listen = Listener
	? (heard: (text: string) => void): void => {
			if (current) return current.stop();
			const r = new Listener();
			r.lang = locale();
			r.interimResults = false;
			r.onresult = (e) => heard(e.results[0][0].transcript);
			r.onend = () => {
				current = null;
				setListening(false);
			};
			current = r;
			setListening(true);
			r.start();
		}
	: null;

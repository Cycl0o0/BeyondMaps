/**
 * The owner's password, and what is derived from it (CONTRACT.md). The password itself is never sent: a proof opens
 * the session, and a key that never leaves the browser or the phone seals what they share. Runs in browsers, Workers
 * and Node, like protocol.ts.
 */
import { type Bytes, fromBase64Url, hkdfSha256, randomBytes, toBase64Url } from "./protocol.ts";

export const ITERATIONS = 600_000;
const PROOF_INFO = "beyondmaps/v1/proof";
const VAULT_INFO = "beyondmaps/v1/vault";
const VAULT_AAD = "beyondmaps/v1/vault/";

const encoder = new TextEncoder();
const decoder = new TextDecoder("utf-8", { fatal: true, ignoreBOM: false });

export interface Account {
	/** 16 bytes, base64url. */
	salt: string;
	iterations: number;
}

export interface PasswordKeys {
	/** What opens a session: base64url, 43 characters. */
	proof: string;
	/** AES-256-GCM key of the vault, raw. */
	vaultKey: Bytes;
}

/** Slow on purpose: about half a second on a phone. */
export async function derivePassword(password: string, account: Account): Promise<PasswordKeys> {
	const typed = await crypto.subtle.importKey("raw", encoder.encode(password.normalize("NFKC")), "PBKDF2", false, ["deriveBits"]);
	const root = new Uint8Array(
		await crypto.subtle.deriveBits({ name: "PBKDF2", hash: "SHA-256", salt: fromBase64Url(account.salt), iterations: account.iterations }, typed, 256),
	);
	const zeros = new Uint8Array(32);
	const [proof, vaultKey] = await Promise.all([
		hkdfSha256(root, zeros, encoder.encode(PROOF_INFO), 32),
		hkdfSha256(root, zeros, encoder.encode(VAULT_INFO), 32),
	]);
	return { proof: toBase64Url(proof), vaultKey };
}

/** The vault key as the browser keeps it: usable, not readable. */
export function importVaultKey(raw: Bytes): Promise<CryptoKey> {
	return crypto.subtle.importKey("raw", raw, "AES-GCM", false, ["encrypt", "decrypt"]);
}

export interface SealedItem {
	iv: string;
	ct: string;
}

export async function sealItem(key: CryptoKey, name: string, text: string, iv: Bytes = randomBytes(12)): Promise<SealedItem> {
	const ct = await crypto.subtle.encrypt({ name: "AES-GCM", iv, additionalData: encoder.encode(VAULT_AAD + name), tagLength: 128 }, key, encoder.encode(text));
	return { iv: toBase64Url(iv), ct: toBase64Url(new Uint8Array(ct)) };
}

/** Throws when the item was sealed with another password, or under another name. */
export async function openItem(key: CryptoKey, name: string, sealed: SealedItem): Promise<string> {
	const plain = await crypto.subtle.decrypt(
		{ name: "AES-GCM", iv: fromBase64Url(sealed.iv), additionalData: encoder.encode(VAULT_AAD + name), tagLength: 128 },
		key,
		fromBase64Url(sealed.ct),
	);
	return decoder.decode(plain);
}

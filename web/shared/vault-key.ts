/**
 * The key of the vault, kept by the browser in a form that can be used and not read. It is left here by the login and
 * taken by the app; signing out clears it. The key a browser and a phone agreed on is kept the same way, under a name
 * of its own (app/state/pairing.ts).
 */
const BASE = "beyondmaps";
const STORE = "keys";
const NAME = "vault";

function open(): Promise<IDBDatabase> {
	return new Promise((resolve, reject) => {
		const request = indexedDB.open(BASE, 1);
		request.onupgradeneeded = () => request.result.createObjectStore(STORE);
		request.onsuccess = () => resolve(request.result);
		request.onerror = () => reject(request.error ?? new Error("no storage"));
	});
}

async function run<T>(mode: IDBTransactionMode, act: (store: IDBObjectStore) => IDBRequest<T>): Promise<T> {
	const base = await open();
	try {
		return await new Promise<T>((resolve, reject) => {
			const request = act(base.transaction(STORE, mode).objectStore(STORE));
			request.onsuccess = () => resolve(request.result);
			request.onerror = () => reject(request.error ?? new Error("no storage"));
		});
	} finally {
		base.close();
	}
}

export async function keepVaultKey(key: CryptoKey, name = NAME): Promise<void> {
	await run("readwrite", (store) => store.put(key, name));
}

/** Null when the browser has forgotten it: what is shared with the phone cannot be read then. */
export async function vaultKey(name = NAME): Promise<CryptoKey | null> {
	try {
		return ((await run("readonly", (store) => store.get(name))) as CryptoKey | undefined) ?? null;
	} catch {
		return null;
	}
}

export async function dropVaultKey(name = NAME): Promise<void> {
	try {
		await run("readwrite", (store) => store.delete(name));
	} catch {
		// Nothing was kept.
	}
}

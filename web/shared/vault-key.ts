/**
 * The key of the vault, kept by the browser in a form that can be used and not read. It is left here by the login and
 * taken by the app; signing out clears it.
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

export async function keepVaultKey(key: CryptoKey): Promise<void> {
	await run("readwrite", (store) => store.put(key, NAME));
}

/** Null when the browser has forgotten it: what is shared with the phone cannot be read then. */
export async function vaultKey(): Promise<CryptoKey | null> {
	try {
		return ((await run("readonly", (store) => store.get(NAME))) as CryptoKey | undefined) ?? null;
	} catch {
		return null;
	}
}

export async function dropVaultKey(): Promise<void> {
	try {
		await run("readwrite", (store) => store.delete(NAME));
	} catch {
		// Nothing was kept.
	}
}

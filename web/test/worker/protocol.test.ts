import { describe, expect, it } from "vite-plus/test";
import {
	type Bytes,
	buildInvite,
	decryptUpdate,
	deriveShare,
	deriveShareBytes,
	encodeInvite,
	encryptUpdate,
	fromBase64Url,
	hashToken,
	hkdfSha256,
	newSecret,
	newToken,
	openText,
	parseFragment,
	parseInvite,
	readPayload,
	sealText,
	ShareDecodeError,
	shareLink,
	type SharePayload,
	toBase64Url,
} from "../../shared/protocol.ts";
import vectors from "../vectors.json";

function hex(text: string): Bytes {
	return Uint8Array.from(text.match(/../g) ?? [], (pair) => Number.parseInt(pair, 16));
}

function toHex(bytes: Uint8Array): string {
	return [...bytes].map((byte) => byte.toString(16).padStart(2, "0")).join("");
}

async function kind(promise: Promise<unknown>): Promise<string> {
	try {
		await promise;
	} catch (error) {
		return error instanceof ShareDecodeError ? error.kind : `other: ${String(error)}`;
	}
	return "no error";
}

const payload: SharePayload = {
	v: 1,
	seq: 7,
	t: 1765710000000,
	lat: 46.118,
	lon: -0.4298,
	acc: 4,
	addr: "Place de la Comédie",
	chg: false,
};

describe("base64url", () => {
	it("round-trips every length without padding", () => {
		for (let length = 0; length < 70; length++) {
			const bytes = Uint8Array.from({ length }, (_, i) => (i * 37 + length) & 0xff);
			const text = toBase64Url(bytes);
			expect(text).toMatch(/^[A-Za-z0-9_-]*$/);
			expect(text.length).toBe(Math.ceil((length * 4) / 3));
			expect([...fromBase64Url(text)]).toEqual([...bytes]);
		}
		expect(toBase64Url(new Uint8Array([0xfb, 0xff, 0xfe]))).toBe("-__-");
	});

	it("rejects what is not base64url", () => {
		for (const text of ["a", "ab=", "a+b/", "a b", "é", "abcde"]) {
			expect(() => fromBase64Url(text), text).toThrow(TypeError);
		}
	});
});

describe("key derivation", () => {
	it("is HKDF-SHA256 (RFC 5869, test case 1)", async () => {
		const okm = await hkdfSha256(
			hex("0b".repeat(22)),
			hex("000102030405060708090a0b0c"),
			hex("f0f1f2f3f4f5f6f7f8f9"),
			42,
		);
		expect(toHex(okm)).toBe(
			"3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865",
		);
	});

	it("gives the id and the key of the known-answer vectors", async () => {
		const secret = fromBase64Url(vectors.secret);
		expect(secret.byteLength).toBe(32);
		const { id, key } = await deriveShareBytes(secret);
		expect(id).toBe(vectors.shareId);
		expect(toBase64Url(key)).toBe(vectors.encKey);
		expect((await deriveShare(secret)).id).toBe(vectors.shareId);
		// The link names the page of a live position of the site (`live` in the answer of /api/v1/me).
		expect(shareLink("https://maps.example.org/anything?x=1", secret, "/live")).toBe(vectors.link);
	});

	it("needs a 32-byte secret", async () => {
		await expect(deriveShare(new Uint8Array(31))).rejects.toThrow(TypeError);
		await expect(deriveShare(new Uint8Array(33))).rejects.toThrow(TypeError);
	});

	it("separates shares: different secrets share nothing", async () => {
		const a = await deriveShareBytes(newSecret());
		const b = await deriveShareBytes(newSecret());
		expect(a.id).not.toBe(b.id);
		expect(toBase64Url(a.key)).not.toBe(toBase64Url(b.key));
		expect(a.id).toMatch(/^[A-Za-z0-9_-]{22}$/);
	});

	it("hashes tokens as the relay stores them", async () => {
		expect(await hashToken(vectors.writeToken)).toBe(vectors.writeTokenHash);
		expect(newToken()).toMatch(/^[A-Za-z0-9_-]{43}$/);
		expect(newToken()).not.toBe(newToken());
	});
});

describe("sealed positions", () => {
	it("match the known-answer vectors", async () => {
		const { id, key } = await deriveShare(fromBase64Url(vectors.secret));
		expect(`beyondmaps/v1/${id}`).toBe(vectors.aad);
		const sealed = await sealText(key, id, vectors.plaintext, fromBase64Url(vectors.iv));
		expect(sealed).toEqual({ iv: vectors.iv, ct: vectors.ct });
		expect(await openText(key, id, { iv: vectors.iv, ct: vectors.ct })).toBe(vectors.plaintext);
		expect(await decryptUpdate(key, id, { iv: vectors.iv, ct: vectors.ct })).toEqual(
			JSON.parse(vectors.plaintext),
		);
	});

	it("round-trip with a fresh IV every time", async () => {
		const { id, key } = await deriveShare(newSecret());
		const first = await encryptUpdate(key, id, payload);
		const second = await encryptUpdate(key, id, payload);
		expect(first.iv).toMatch(/^[A-Za-z0-9_-]{16}$/);
		expect(first.iv).not.toBe(second.iv);
		expect(first.ct).not.toBe(second.ct);
		// Ciphertext is the plaintext plus the 16-byte tag.
		expect(fromBase64Url(first.ct).byteLength).toBe(
			new TextEncoder().encode(JSON.stringify(payload)).byteLength + 16,
		);
		expect(await decryptUpdate(key, id, first)).toEqual(payload);
		expect(await decryptUpdate(key, id, second)).toEqual(payload);
	});

	it("cannot be read with another link, moved to another share or altered", async () => {
		const mine = await deriveShare(newSecret());
		const other = await deriveShare(newSecret());
		const sealed = await encryptUpdate(mine.key, mine.id, payload);
		expect(await kind(decryptUpdate(other.key, mine.id, sealed))).toBe("bad_key");
		expect(await kind(decryptUpdate(mine.key, other.id, sealed))).toBe("bad_key");
		const bytes = fromBase64Url(sealed.ct);
		bytes[3] = bytes[3]! ^ 1;
		expect(
			await kind(decryptUpdate(mine.key, mine.id, { iv: sealed.iv, ct: toBase64Url(bytes) })),
		).toBe("bad_key");
		expect(
			await kind(decryptUpdate(mine.key, mine.id, { iv: sealed.iv, ct: sealed.ct.slice(0, -4) })),
		).toBe("bad_key");
		expect(
			await kind(decryptUpdate(mine.key, mine.id, { iv: sealed.iv.slice(4), ct: sealed.ct })),
		).toBe("bad_key");
		expect(await kind(decryptUpdate(mine.key, mine.id, { iv: "not base64!", ct: sealed.ct }))).toBe(
			"bad_key",
		);
	});

	it("must hold a position", async () => {
		const { id, key } = await deriveShare(newSecret());
		for (const text of [
			"not json",
			"[]",
			"null",
			'{"v":1}',
			'{"v":1,"seq":1,"t":1,"lat":91,"lon":0}',
			'{"v":1,"seq":-1,"t":1,"lat":0,"lon":0}',
			'{"v":1,"seq":1,"t":1,"lat":"1","lon":0}',
		]) {
			expect(await kind(decryptUpdate(key, id, await sealText(key, id, text))), text).toBe(
				"bad_payload",
			);
		}
	});

	it("drops optional fields of the wrong type and keeps the rest", () => {
		const read = readPayload({
			...payload,
			acc: "4",
			alt: 12,
			spd: -1,
			crs: 370,
			bat: 140,
			src: "",
			name: 5,
			chg: "no",
			addr: "x".repeat(400),
			extra: true,
		});
		expect(read).toEqual({
			v: 1,
			seq: 7,
			t: 1765710000000,
			lat: 46.118,
			lon: -0.4298,
			alt: 12,
			crs: 10,
			bat: 100,
			addr: "x".repeat(300),
		});
	});
});

describe("viewer links", () => {
	it("carry the secret in the fragment only", () => {
		const secret = newSecret();
		const link = shareLink("https://maps.example.org", secret);
		expect(link).toMatch(/^https:\/\/maps\.example\.org\/#[A-Za-z0-9_-]{43}$/);
		const text = toBase64Url(secret);
		for (const input of [`#${text}`, text, link, `#${text}.`, `#${text})`, `#${text}&x=1`]) {
			expect([...(parseFragment(input) ?? [])], input).toEqual([...secret]);
		}
	});

	it("are refused when incomplete", () => {
		const text = toBase64Url(newSecret());
		for (const input of [
			"",
			"#",
			`#${text.slice(0, 42)}`,
			`#${text}A`,
			"#not a secret",
			`#${text.slice(0, 20)} ${text.slice(20)}`,
		]) {
			expect(parseFragment(input), input).toBeNull();
		}
	});
});

describe("invitations", () => {
	const invite = {
		server: vectors.invite.server,
		key: vectors.invite.key,
		name: vectors.invite.name,
	};

	it("match the known-answer vectors", () => {
		expect(encodeInvite(invite)).toBe(vectors.invite.payload);
		expect(buildInvite(invite)).toBe(vectors.invite.link);
		expect(new TextDecoder().decode(fromBase64Url(vectors.invite.payload))).toBe(
			vectors.invite.json,
		);
		expect(vectors.invite.appLink).toBe(`beyondmaps://join?c=${vectors.invite.payload}`);
	});

	it("are read from a link, a fragment or the bare payload", () => {
		const expected = { v: 1, ...invite };
		for (const input of [
			vectors.invite.link,
			`#${vectors.invite.payload}`,
			vectors.invite.payload,
			` ${vectors.invite.payload}\n`,
		]) {
			expect(parseInvite(input), input).toEqual(expected);
		}
		const local = buildInvite({ server: "http://localhost:5173/", key: invite.key, name: "Dev" });
		expect(local.startsWith("http://localhost:5173/join#")).toBe(true);
		expect(parseInvite(local)).toEqual({
			v: 1,
			server: "http://localhost:5173",
			key: invite.key,
			name: "Dev",
		});
	});

	it("are refused when they are not invitations", () => {
		const encode = (value: unknown) => toBase64Url(new TextEncoder().encode(JSON.stringify(value)));
		const good = { v: 1, ...invite };
		const bad = [
			"",
			"#",
			"not base64url!",
			toBase64Url(new Uint8Array([0xff, 0xfe])),
			encode("text"),
			encode(null),
			encode({ ...good, v: 2 }),
			encode({ ...good, server: "http://maps.example.org" }),
			encode({ ...good, server: "https://maps.example.org/" }),
			encode({ ...good, server: "javascript:alert(1)" }),
			encode({ ...good, key: "short" }),
			encode({ ...good, key: undefined }),
			encode({ ...good, name: "" }),
			encode({ ...good, name: " padded " }),
			encode({ ...good, name: "x".repeat(41) }),
			vectors.invite.payload.slice(0, -3),
		];
		for (const input of bad) {
			expect(parseInvite(input), input).toBeNull();
		}
		expect(() => encodeInvite({ ...invite, key: "short" })).toThrow(TypeError);
		expect(() => encodeInvite({ ...invite, server: "http://example.com" })).toThrow(TypeError);
		expect(() => encodeInvite({ ...invite, name: "" })).toThrow(TypeError);
	});
});

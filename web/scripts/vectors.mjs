#!/usr/bin/env node
// Writes test/vectors.json: the known answers of the share protocol, of the password, of the vault and of a pairing, which the tests
// of this site and those of the phone (app/src/test) both read. They come from Node's own crypto, not from the code they
// check. Everything in them is made up: the site, the people, the places, the password.
//
//   node scripts/vectors.mjs
import { createCipheriv, createECDH, createHash, hkdfSync, pbkdf2Sync } from "node:crypto";
import { writeFileSync } from "node:fs";

const b64 = (bytes) => Buffer.from(bytes).toString("base64url");
const zeros = Buffer.alloc(32);
/** Bytes that are no one's secret: each is the one before plus a step. */
const counted = (length, first, step) => Buffer.from(Array.from({ length }, (_, i) => (first + i * step) & 0xff));
const derive = (from, info, length) => Buffer.from(hkdfSync("sha256", from, zeros, info, length));
const hash = (text) => b64(createHash("sha256").update(text, "utf8").digest());

/** AES-256-GCM, the tag after the ciphertext. */
function seal(key, iv, aad, plaintext) {
	const cipher = createCipheriv("aes-256-gcm", key, iv);
	cipher.setAAD(Buffer.from(aad, "utf8"));
	return Buffer.concat([cipher.update(plaintext, "utf8"), cipher.final(), cipher.getAuthTag()]);
}

const SITE = "https://maps.example.org";

// ----- a share -----

const secret = counted(32, 7, 13);
const shareId = b64(derive(secret, "beyondmaps/v1/id", 16));
const encKey = derive(secret, "beyondmaps/v1/key", 32);
const shareAad = `beyondmaps/v1/${shareId}`;
const shareIv = counted(12, 1, 29);
const position = JSON.stringify({
	v: 1,
	seq: 42,
	t: 1765710000000,
	sent: 1765710001000,
	lat: 52.5219,
	lon: 13.4132,
	acc: 4,
	alt: 23,
	spd: 1.2,
	crs: 270,
	src: "satellite",
	addr: "Alexanderplatz 1, 10178 Berlin, Germany",
	name: "Robin",
	bat: 87,
	chg: false,
});
const writeToken = b64(counted(32, 11, 5));

// ----- an invitation -----

const invite = { v: 1, server: SITE, key: b64(counted(32, 2, 3)), name: "Zoé" };
const inviteJson = JSON.stringify(invite);
const payload = b64(Buffer.from(inviteJson, "utf8"));

// ----- the password, and what it seals -----

// Typed with combining accents and a ligature: NFKC makes one text of the ways to type it.
const typed = "Cafe\u0301 \uFB01ni, l\u2019e\u0301te\u0301 arrive 42";
const password = typed.normalize("NFKC");
const salt = counted(16, 0, 1);
const iterations = 600_000;
const root = pbkdf2Sync(Buffer.from(password, "utf8"), salt, iterations, 32, "sha256");
const proof = b64(derive(root, "beyondmaps/v1/proof", 32));
const vaultKey = derive(root, "beyondmaps/v1/vault", 32);

const item = "places";
const vaultAad = `beyondmaps/v1/vault/${item}`;
const vaultIv = counted(12, 0xa0, 1);
const places = JSON.stringify({
	v: 1,
	places: [
		{ id: "0b1f4c1e-7c1a-4a53-9a55-0c3f6a1f2d10", name: "Maison", position: { lat: 52.5163, lon: 13.3777 }, kind: "Address", role: "Home", where: "Pariser Platz 1, 10117 Berlin", created: 1765957000, updatedAt: 1765957000000 },
		{ id: "5d3b8c6a-2f0e-4c7e-8f1d-9b2a7c4e6f80", name: "Café d\u2019été", position: { lat: 52.5219, lon: 13.4132 }, updatedAt: 1765957100000, deleted: true },
	],
});

// ----- a browser and a phone -----

const OPEN_SITE = "https://open.example.org";
/** Each a half of a key agreement on P-256, from a number that is no one's secret. */
const half = (first, step) => {
	const ecdh = createECDH("prime256v1");
	ecdh.setPrivateKey(counted(32, first, step));
	return ecdh;
};
const browser = half(3, 7);
const phone = half(5, 11);
const browserPoint = browser.getPublicKey();
const code = browser.getPublicKey(null, "compressed");
const phoneKey = phone.getPublicKey();
const agreed = phone.computeSecret(browserPoint);
const pairingId = b64(derive(code, "beyondmaps/v1/pairing/id", 16));
const pairingSalt = createHash("sha256").update(Buffer.concat([code, phoneKey])).digest();
const pairingKey = Buffer.from(hkdfSync("sha256", agreed, pairingSalt, "beyondmaps/v1/pairing/key", 32));
const pairingCheck = String(Buffer.from(hkdfSync("sha256", agreed, pairingSalt, "beyondmaps/v1/pairing/check", 4)).readUInt32BE(0) % 10_000).padStart(4, "0");
const helloAad = `beyondmaps/v1/pairing/${pairingId}/hello`;
const helloIv = counted(12, 9, 17);
const hello = JSON.stringify({ v: 1, name: "Téléphone de Zoé" });
const sentAad = `beyondmaps/v1/pairing/${pairingId}/sent`;
const sentIv = counted(12, 0x40, 3);
const sent = JSON.stringify({ v: 1, at: 1766230000000, k: "place", n: "Café des Sélénites", p: [46.11799, -0.42984] });
const wayIv = counted(12, 0x51, 5);
const way = JSON.stringify({ v: 1, at: 1766230060000, k: "route", m: "walk", f: { n: "Gare de Sainte-Lune", p: [46.1212, -0.4257] }, to: { n: "Café des Sélénites", p: [46.11799, -0.42984] } });

const vectors = {
	description:
		"Known answers for the share protocol of BeyondMaps, version 1, written by scripts/vectors.mjs. base64url without padding; HKDF-SHA256 with a salt of 32 zero bytes; AES-256-GCM with the 16-byte tag appended to the ciphertext and aad as additional data.",
	secret: b64(secret),
	shareId,
	encKey: b64(encKey),
	link: `${SITE}/live#${b64(secret)}`,
	aad: shareAad,
	iv: b64(shareIv),
	plaintext: position,
	ct: b64(seal(encKey, shareIv, shareAad, position)),
	writeToken,
	writeTokenHash: hash(writeToken),
	invite: {
		server: invite.server,
		key: invite.key,
		name: invite.name,
		json: inviteJson,
		payload,
		link: `${SITE}/join#${payload}`,
		appLink: `beyondmaps://join?c=${payload}`,
	},
	account: {
		description: "PBKDF2-HMAC-SHA256 of the password in NFKC then UTF-8; HKDF-SHA256 of the root with a salt of 32 zero bytes. `typed` holds combining characters and a ligature, `password` is its NFKC form.",
		typed,
		password,
		salt: b64(salt),
		iterations,
		root: b64(root),
		proofInfo: "beyondmaps/v1/proof",
		proof,
		proofHash: hash(proof),
		vaultInfo: "beyondmaps/v1/vault",
		vaultKey: b64(vaultKey),
	},
	vault: {
		description: "One item sealed with account.vaultKey: AES-256-GCM, tag appended, the aad as additional data.",
		name: item,
		aad: vaultAad,
		iv: b64(vaultIv),
		plaintext: places,
		ct: b64(seal(vaultKey, vaultIv, vaultAad, places)),
	},
	pairing: {
		description:
			"A browser and a phone agree on a key (ECDH on P-256). `code` is the browser's public key written short (33 bytes), which the phone reads off the screen; `phone.key` the phone's, written whole (65 bytes), which the site passes on. `id` is HKDF-SHA256 of the code (salt of 32 zero bytes, 16 bytes); `key` is HKDF-SHA256 of the agreed secret, with SHA-256(code then phone.key) as salt; `check` is four bytes made the same way under another name, read as a number, of which the last four digits are what the phone shows and the browser asks for. What they seal is AES-256-GCM as above; `sent` and `way` are a place and a way sent to the phone.",
		browser: { d: b64(browser.getPrivateKey()), x: b64(browserPoint.subarray(1, 33)), y: b64(browserPoint.subarray(33)) },
		code: b64(code),
		link: `${OPEN_SITE}/#pair:${b64(code)}`,
		phone: { d: b64(phone.getPrivateKey()), key: b64(phoneKey) },
		agreed: b64(agreed),
		idInfo: "beyondmaps/v1/pairing/id",
		id: pairingId,
		keyInfo: "beyondmaps/v1/pairing/key",
		key: b64(pairingKey),
		checkInfo: "beyondmaps/v1/pairing/check",
		check: pairingCheck,
		hello: { aad: helloAad, iv: b64(helloIv), plaintext: hello, ct: b64(seal(pairingKey, helloIv, helloAad, hello)) },
		sent: { aad: sentAad, iv: b64(sentIv), plaintext: sent, ct: b64(seal(pairingKey, sentIv, sentAad, sent)) },
		way: { aad: sentAad, iv: b64(wayIv), plaintext: way, ct: b64(seal(pairingKey, wayIv, sentAad, way)) },
	},
};
writeFileSync(new URL("../test/vectors.json", import.meta.url), `${JSON.stringify(vectors, null, "\t")}\n`);
console.log("test/vectors.json written");

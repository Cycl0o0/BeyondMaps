#!/usr/bin/env node
// Writes test/vectors.json: the known answers of the share protocol, of the password and of the vault, which the tests
// of this site and those of the phone (app/src/test) both read. They come from Node's own crypto, not from the code they
// check. Everything in them is made up: the site, the people, the places, the password.
//
//   node scripts/vectors.mjs
import { createCipheriv, createHash, hkdfSync, pbkdf2Sync } from "node:crypto";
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
};
writeFileSync(new URL("../test/vectors.json", import.meta.url), `${JSON.stringify(vectors, null, "\t")}\n`);
console.log("test/vectors.json written");

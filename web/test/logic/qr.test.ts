// The code a phone reads off the screen (shared/qr.ts). What it draws is kept in testdata/qr.json, which the tests of
// the phone read back with the reader the app uses (app/src/test, PairingTest): the two cannot come apart unnoticed.
//
// To write the file again after the code changed what it draws: QR_WRITE=1 npm test -- run test/logic/qr.test.ts
import { existsSync, readFileSync, writeFileSync } from "node:fs";
import { describe, expect, it } from "vite-plus/test";
import { qr, qrPath } from "../../shared/qr.ts";
import vectors from "../vectors.json" with { type: "json" };

const FILE = new URL("../../../testdata/qr.json", import.meta.url);
/** From the smallest size to the tenth: a word, the address of a pairing, one for a long host name, and what fills the seventh size and the tenth. */
const TEXTS = ["BeyondMaps", vectors.pairing.link, `https://a-rather-long-name-for-a-site.example.org/#pair:${vectors.pairing.code}`, "y".repeat(110), "v".repeat(213)];
const rows = (text: string): string[] => qr(text).map((row) => row.map((dark) => (dark ? "1" : "0")).join(""));

describe("a code to read off the screen", () => {
	it("draws what the file says, which the phone's reader reads", () => {
		const drawn = TEXTS.map((text) => ({ text, rows: rows(text) }));
		if (process.env.QR_WRITE === "1" || !existsSync(FILE)) {
			writeFileSync(FILE, `[\n${drawn.map((one) => `  ${JSON.stringify(one)}`).join(",\n")}\n]\n`);
		}
		expect(drawn).toEqual(JSON.parse(readFileSync(FILE, "utf8")));
	});

	it("is the smallest square that holds the text, with its three corners", () => {
		const sizes = TEXTS.map((text) => qr(text).length);
		expect(sizes).toEqual([21, 37, 41, 45, 57]);
		// What fills a size to the last byte, and what needs the next.
		expect([14, 15, 84, 85, 180, 181, 213].map((n) => qr("x".repeat(n)).length)).toEqual([21, 25, 37, 41, 53, 57, 57]);
		expect(() => qr("x".repeat(214))).toThrow(RangeError);
		// Letters with accents count for the bytes they are.
		expect(qr("é".repeat(7)).length).toBe(21);
		expect(qr("é".repeat(8)).length).toBe(25);
		const corner = ["1111111", "1000001", "1011101", "1011101", "1011101", "1000001", "1111111"];
		for (const text of TEXTS) {
			const drawn = rows(text);
			const size = drawn.length;
			expect(drawn.slice(0, 7).map((row) => row.slice(0, 7)), text).toEqual(corner);
			expect(drawn.slice(0, 7).map((row) => row.slice(size - 7)), text).toEqual(corner);
			expect(drawn.slice(size - 7).map((row) => row.slice(0, 7)), text).toEqual(corner);
			// Around each, a light band; and the module that is always dark.
			expect(drawn[7]!.slice(0, 8) + drawn[7]!.slice(size - 8), text).toBe("0".repeat(16));
			expect(drawn[size - 8]![8], text).toBe("1");
			expect(drawn.every((row) => row.length === size), text).toBe(true);
		}
	});

	it("is drawn as one path, in a light margin", () => {
		const grid = qr("BeyondMaps");
		const { d, size } = qrPath(grid);
		expect(size).toBe(21 + 8);
		// The first row of a corner: seven dark modules in one stroke, four modules in.
		expect(d.startsWith("M4 4h7v1h-7z")).toBe(true);
		const dark = grid.flat().filter(Boolean).length;
		expect([...d.matchAll(/h(\d+)v1/g)].reduce((sum, m) => sum + Number(m[1]), 0)).toBe(dark);
		expect(qrPath(grid, 0).size).toBe(21);
	});
});

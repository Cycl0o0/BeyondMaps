/**
 * A QR code (ISO/IEC 18004), for the address a phone reads off the screen: text as bytes, with the second of the four
 * levels of error correction (M), in the smallest of the first ten sizes that holds it. Nothing of what it draws is
 * sent anywhere: the code is made here.
 */

/** Error-correction codewords of each block, and the number of blocks, at level M of versions 1 to 10. */
const EC = [10, 16, 26, 18, 24, 16, 18, 22, 22, 26];
const BLOCKS = [1, 1, 1, 2, 2, 4, 4, 4, 5, 5];
/** Where the alignment patterns stand, by version. */
const ALIGN = [[], [6, 18], [6, 22], [6, 26], [6, 30], [6, 34], [6, 22, 38], [6, 24, 42], [6, 26, 46], [6, 28, 50]];

/** The modules of a version that are neither a pattern nor a word about the code itself, in codewords. */
function codewords(version: number): number {
	let modules = (16 * version + 128) * version + 64;
	if (version >= 2) {
		const align = Math.floor(version / 7) + 2;
		modules -= (25 * align - 10) * align - 55;
		if (version >= 7) modules -= 36;
	}
	return Math.floor(modules / 8);
}

const dataWords = (version: number): number => codewords(version) - EC[version - 1]! * BLOCKS[version - 1]!;

// ----- Reed-Solomon over GF(256), x⁸ + x⁴ + x³ + x² + 1 -----

function times(a: number, b: number): number {
	let out = 0;
	for (let i = 7; i >= 0; i--) {
		out = (out << 1) ^ ((out >>> 7) * 0x11d);
		out ^= ((b >>> i) & 1) * a;
	}
	return out;
}

/** The divisor whose roots are the first [degree] powers of 2. */
function divisor(degree: number): number[] {
	const out = Array<number>(degree).fill(0);
	out[degree - 1] = 1;
	let root = 1;
	for (let i = 0; i < degree; i++) {
		for (let j = 0; j < degree; j++) {
			out[j] = times(out[j]!, root) ^ (j + 1 < degree ? out[j + 1]! : 0);
		}
		root = times(root, 2);
	}
	return out;
}

function remainder(data: readonly number[], by: readonly number[]): number[] {
	const out = Array<number>(by.length).fill(0);
	for (const byte of data) {
		const factor = byte ^ out.shift()!;
		out.push(0);
		by.forEach((coefficient, i) => (out[i] = out[i]! ^ times(coefficient, factor)));
	}
	return out;
}

/** The data cut in blocks, each followed by its correction, then dealt out one codeword of each block at a time. */
function interleaved(data: readonly number[], version: number): number[] {
	const blocks = BLOCKS[version - 1]!;
	const ec = EC[version - 1]!;
	const total = codewords(version);
	const short = Math.floor(total / blocks) - ec;
	const longer = total % blocks;
	const by = divisor(ec);
	const cut: number[][] = [];
	for (let i = 0, at = 0; i < blocks; i++) {
		const words = data.slice(at, (at += short + (i < blocks - longer ? 0 : 1)));
		cut.push([...words, ...(words.length === short ? [NaN] : []), ...remainder(words, by)]);
	}
	const out: number[] = [];
	for (let i = 0; i < cut[0]!.length; i++) {
		for (const block of cut) {
			// A short block has no last data codeword.
			if (!Number.isNaN(block[i]!)) out.push(block[i]!);
		}
	}
	return out;
}

/** The bytes of [text] as data codewords of [version]: how it is written, how long it is, the text, and the filling. */
function written(bytes: Uint8Array, version: number): number[] {
	const bits: number[] = [];
	const put = (value: number, length: number) => {
		for (let i = length - 1; i >= 0; i--) bits.push((value >>> i) & 1);
	};
	put(4, 4);
	put(bytes.length, version < 10 ? 8 : 16);
	for (const byte of bytes) put(byte, 8);
	const room = dataWords(version) * 8;
	put(0, Math.min(4, room - bits.length));
	put(0, (8 - (bits.length % 8)) % 8);
	for (let fill = 0xec; bits.length < room; fill ^= 0xec ^ 0x11) put(fill, 8);
	const out: number[] = [];
	for (let i = 0; i < bits.length; i += 8) out.push(bits.slice(i, i + 8).reduce((byte, bit) => (byte << 1) | bit, 0));
	return out;
}

const MASKS: ((x: number, y: number) => boolean)[] = [
	(x, y) => (x + y) % 2 === 0,
	(_, y) => y % 2 === 0,
	(x) => x % 3 === 0,
	(x, y) => (x + y) % 3 === 0,
	(x, y) => (Math.floor(x / 3) + Math.floor(y / 2)) % 2 === 0,
	(x, y) => ((x * y) % 2) + ((x * y) % 3) === 0,
	(x, y) => (((x * y) % 2) + ((x * y) % 3)) % 2 === 0,
	(x, y) => (((x + y) % 2) + ((x * y) % 3)) % 2 === 0,
];

/** What a reader would take for a corner of the code, in a row or a column. */
const CORNERS = [
	[true, false, true, true, true, false, true, false, false, false, false],
	[false, false, false, false, true, false, true, true, true, false, true],
];

/** How hard a code is to read, by the standard's four counts: the lower the better. */
function penalty(grid: boolean[][]): number {
	const size = grid.length;
	let out = 0;
	let dark = 0;
	const lines = [...grid, ...grid.map((_, x) => grid.map((row) => row[x]!))];
	for (const line of lines) {
		for (let i = 0, run = 1; i < size; i++, run++) {
			if (i + 1 === size || line[i + 1] !== line[i]) {
				if (run >= 5) out += run - 2;
				run = 0;
			}
		}
		for (let i = 0; i + 11 <= size; i++) {
			if (CORNERS.some((corner) => corner.every((module, j) => line[i + j] === module))) out += 40;
		}
	}
	for (let y = 0; y < size; y++) {
		for (let x = 0; x < size; x++) {
			if (grid[y]![x]) dark++;
			if (x + 1 < size && y + 1 < size && grid[y]![x] === grid[y]![x + 1] && grid[y]![x] === grid[y + 1]![x] && grid[y]![x] === grid[y + 1]![x + 1]) out += 3;
		}
	}
	return out + (Math.ceil(Math.abs(dark * 20 - size * size * 10) / (size * size)) - 1) * 10;
}

/** The modules of the code for [text], row by row, true for a dark one. Throws when the text is too long for the tenth size (213 bytes). */
export function qr(text: string): boolean[][] {
	const bytes = new TextEncoder().encode(text);
	const version = EC.findIndex((_, i) => dataWords(i + 1) * 8 >= 4 + (i + 1 < 10 ? 8 : 16) + bytes.length * 8) + 1;
	if (version === 0) {
		throw new RangeError("too long for a code");
	}
	const size = 17 + 4 * version;
	const grid = Array.from({ length: size }, () => Array<boolean>(size).fill(false));
	/** What is not data: the patterns, and what the code says of itself. */
	const fixed = Array.from({ length: size }, () => Array<boolean>(size).fill(false));
	const set = (x: number, y: number, dark: boolean) => {
		if (x < 0 || y < 0 || x >= size || y >= size) return;
		grid[y]![x] = dark;
		fixed[y]![x] = true;
	};
	const ring = (dx: number, dy: number) => Math.max(Math.abs(dx), Math.abs(dy));
	for (let i = 0; i < size; i++) {
		set(6, i, i % 2 === 0);
		set(i, 6, i % 2 === 0);
	}
	for (const [cx, cy] of [[3, 3], [size - 4, 3], [3, size - 4]] as const) {
		for (let dy = -4; dy <= 4; dy++) for (let dx = -4; dx <= 4; dx++) set(cx + dx, cy + dy, ring(dx, dy) !== 2 && ring(dx, dy) !== 4);
	}
	const at = ALIGN[version - 1]!;
	for (const cy of at) {
		for (const cx of at) {
			// Not where a corner stands.
			if ((cx === 6 && cy === 6) || (cx === 6 && cy === size - 7) || (cx === size - 7 && cy === 6)) continue;
			for (let dy = -2; dy <= 2; dy++) for (let dx = -2; dx <= 2; dx++) set(cx + dx, cy + dy, ring(dx, dy) !== 1);
		}
	}
	/** Fifteen bits beside the corners, twice: the level of correction (M: 00) and the mask, with their own correction. */
	const format = (mask: number) => {
		let rest = mask;
		for (let i = 0; i < 10; i++) rest = (rest << 1) ^ ((rest >>> 9) * 0x537);
		const bits = ((mask << 10) | rest) ^ 0x5412;
		const bit = (i: number) => ((bits >>> i) & 1) === 1;
		for (let i = 0; i <= 5; i++) set(8, i, bit(i));
		set(8, 7, bit(6));
		set(8, 8, bit(7));
		set(7, 8, bit(8));
		for (let i = 9; i < 15; i++) set(14 - i, 8, bit(i));
		for (let i = 0; i < 8; i++) set(size - 1 - i, 8, bit(i));
		for (let i = 8; i < 15; i++) set(8, size - 15 + i, bit(i));
		set(8, size - 8, true);
	};
	format(0);
	if (version >= 7) {
		// Eighteen bits, twice: the version, with its own correction.
		let rest = version;
		for (let i = 0; i < 12; i++) rest = (rest << 1) ^ ((rest >>> 11) * 0x1f25);
		const bits = (version << 12) | rest;
		for (let i = 0; i < 18; i++) {
			const dark = ((bits >>> i) & 1) === 1;
			set(size - 11 + (i % 3), Math.floor(i / 3), dark);
			set(Math.floor(i / 3), size - 11 + (i % 3), dark);
		}
	}
	// The codewords, bit by bit, up and down two columns at a time from the bottom right, around what is fixed.
	const words = interleaved(written(bytes, version), version);
	let n = 0;
	for (let right = size - 1; right >= 1; right -= 2) {
		if (right === 6) right = 5;
		for (let step = 0; step < size; step++) {
			for (let j = 0; j < 2; j++) {
				const x = right - j;
				const y = ((right + 1) & 2) === 0 ? size - 1 - step : step;
				if (!fixed[y]![x] && n < words.length * 8) {
					grid[y]![x] = ((words[n >>> 3]! >>> (7 - (n & 7))) & 1) === 1;
					n++;
				}
			}
		}
	}
	// Masked by the one of the eight ways that leaves it easiest to read.
	const masked = (mask: number): boolean[][] => {
		format(mask);
		return grid.map((row, y) => row.map((dark, x) => (fixed[y]![x] ? dark : dark !== MASKS[mask]!(x, y))));
	};
	let best = masked(0);
	let least = penalty(best);
	for (let mask = 1; mask < 8; mask++) {
		const tried = masked(mask);
		const cost = penalty(tried);
		if (cost < least) {
			best = tried;
			least = cost;
		}
	}
	return best;
}

/** The code as the `d` of an SVG path, a square for each dark module, in a box [margin] modules wider on every side. */
export function qrPath(grid: boolean[][], margin = 4): { d: string; size: number } {
	let d = "";
	grid.forEach((row, y) => {
		for (let x = 0; x < row.length; x++) {
			if (!row[x]) continue;
			let end = x;
			while (row[end + 1]) end++;
			d += `M${x + margin} ${y + margin}h${end - x + 1}v1h${x - end - 1}z`;
			x = end;
		}
	});
	return { d, size: grid.length + 2 * margin };
}

// The pace of a visitor (src/visitor.ts), kept by the limiters the site names to Cloudflare (cloudflare.config.ts): the other tests of a public site put stand-ins in their place.
import { createExecutionContext } from "cloudflare:test";
import { env } from "cloudflare:workers";
import { describe, expect, it } from "vite-plus/test";
import worker from "../../src/index.ts";

const files: Record<string, string> = { "/app/main-abc.js": "code" };
const assets = { fetch: async (request: Request) => (files[new URL(request.url).pathname] ? new Response(files[new URL(request.url).pathname]) : new Response(null, { status: 404 })) };

const ask = (path: string, address: string) => worker.fetch(new Request(`https://open.test${path}`, { headers: { "CF-Connecting-IP": address } }) as never, { ...env, ASSETS: assets } as never, createExecutionContext());

/** The limiters count by the minute of the clock: a run that a new minute cuts in two is made again, from another address. */
async function within<T>(run: (address: string) => Promise<T>): Promise<T> {
	const minute = () => Math.floor(Date.now() / 60_000);
	for (let attempt = 0; ; attempt++) {
		const began = minute();
		const result = await run(`203.0.113.${attempt + 1}`);
		if (minute() === began) return result;
	}
}

describe("the limiters of a public site", () => {
	it("let one address ask three hundred times in a minute, and another go on", async () => {
		const answers = await within(async (address) => {
			const all: number[] = [];
			for (let i = 0; i < 303; i++) all.push((await ask("/api/v1/usage", address)).status);
			all.push((await ask("/api/v1/usage", "203.0.113.200")).status);
			return all;
		});
		expect(answers.slice(0, 300).filter((status) => status !== 200)).toEqual([]);
		expect(answers.slice(300)).toEqual([429, 429, 429, 200]);
	});

	it("count the files of the app against nobody", async () => {
		const answers = await within(async (address) => {
			const all: number[] = [];
			for (let i = 0; i < 320; i++) all.push((await ask("/app/main-abc.js", address)).status);
			return all;
		});
		expect(answers.filter((status) => status !== 200)).toEqual([]);
	});
});

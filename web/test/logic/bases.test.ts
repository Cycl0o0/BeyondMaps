import { afterEach, describe, expect, it } from "vite-plus/test";
import { ServiceError } from "../../app/data/http.ts";
import { baseStyle, lack } from "../../app/map/bases.ts";

/** The maps of the four services (app/map/bases.ts): which of them can be shown by this build, for this site. */
describe("a base map that cannot be shown", () => {
	const asked = globalThis.fetch;
	afterEach(() => {
		globalThis.fetch = asked;
	});

	it("lacks a key, or its style", () => {
		expect(lack("Here", ["mapbox", "here"], true)).toBeNull();
		expect(lack("Here", ["mapbox", "here"], false)).toBe("Style");
		// Without a key, the style would be of no use.
		expect(lack("Here", ["mapbox"], false)).toBe("Key");
		expect(lack("TomTom", ["mapbox", "tomtom"], false)).toBeNull();
		expect(lack("Esri", ["mapbox"], true)).toBe("Key");
		expect(lack("Mapbox", ["here"], true)).toBe("Key");
	});

	it("is held to lack no key before the server has said which services have one", () => {
		expect(lack("Esri", null, true)).toBeNull();
		expect(lack("Here", null, false)).toBe("Style");
	});

	it("fails as a service does when the style of HERE is not in the build", async () => {
		const wanted: string[] = [];
		globalThis.fetch = async (input) => {
			wanted.push(String(input));
			return new Response("Not found\n", { status: 404 });
		};
		const failed: unknown = await baseStyle("Here", "Explore", true, "fr").catch((error: unknown) => error);
		expect(wanted).toEqual(["/app/here/berlin-night.json"]);
		expect(failed).toBeInstanceOf(ServiceError);
		expect((failed as ServiceError).failure).toBe("NotFound");
	});
});

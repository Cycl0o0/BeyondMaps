import { describe, expect, it } from "vite-plus/test";
import {
	type ConnectionState,
	encryptUpdate,
	newSecret,
	ShareConnection,
	type ShareUpdate,
	deriveShare,
} from "../../shared/protocol.ts";
import {
	addMember,
	call,
	createShare,
	ORIGIN,
	position,
	publish,
	type TestShare,
	transport,
	until,
} from "./helpers.ts";

/** A viewer following `secret`, with short timers and everything it emitted. */
function follow(secret: TestShare["secret"], options: { sockets?: () => boolean } = {}) {
	const wires = transport(options);
	const states: ConnectionState[] = [];
	const updates: ShareUpdate[] = [];
	const connection = new ShareConnection({
		server: ORIGIN,
		secret,
		fetch: (url) => wires.fetch(url),
		openSocket: (url) => wires.openSocket(url),
		pollIntervalMs: 25,
		pingIntervalMs: 40,
		minBackoffMs: 10,
		maxBackoffMs: 40,
	});
	connection.on("state", (state) => states.push(state));
	connection.on("update", (update) => updates.push(update));
	connection.start();
	return { connection, states, updates, wires };
}

describe("following a share", () => {
	it("says so when there is no such share", async () => {
		const viewer = follow(newSecret());
		expect(viewer.connection.state).toBe("connecting");
		await until(() => viewer.connection.state === "not_found");
		expect(viewer.states).toEqual(["not_found"]);
		expect(viewer.updates).toEqual([]);
		expect(viewer.wires.opened).toHaveLength(0);
	});

	it("is live before the first position, then shows positions in order", async () => {
		const share = await createShare((await addMember()).key);
		const viewer = follow(share.secret);
		await until(() => viewer.connection.transport === "socket");
		expect(viewer.connection.state).toBe("live");
		expect(viewer.connection.id).toBe(share.id);
		expect(viewer.connection.lastUpdate).toBeNull();
		expect(viewer.connection.age()).toBeNull();
		expect(viewer.connection.expiresAt).toBe(share.expiresAt);
		expect(Math.abs(viewer.connection.serverNow() - Date.now())).toBeLessThan(1000);

		for (const seq of [1, 2, 3]) {
			await publish(share, seq, { addr: `stop ${seq}` });
		}
		await until(() => viewer.updates.length === 3);
		expect(viewer.updates.map((update) => update.payload.seq)).toEqual([1, 2, 3]);
		expect(viewer.updates[2]!.payload).toMatchObject({
			lat: position(3).lat,
			addr: "stop 3",
			name: "Tester",
		});
		expect(viewer.updates[2]!.receivedAt).toBeLessThanOrEqual(viewer.connection.serverNow() + 5);
		expect(viewer.connection.lastUpdate).toBe(viewer.updates[2]);
		expect(viewer.connection.age()).toBeGreaterThanOrEqual(0);
		expect(viewer.connection.age()).toBeLessThan(5_000);
		expect(viewer.states).toEqual(["live"]);
		viewer.connection.close();
	});

	it("shows the last position at once to someone who arrives late", async () => {
		const share = await createShare((await addMember()).key);
		await publish(share, 4);
		const viewer = follow(share.secret);
		await until(() => viewer.updates.length === 1);
		expect(viewer.updates[0]!.payload.seq).toBe(4);
		// The snapshot said how many were watching; the socket repeats the same position and it is shown once.
		expect(viewer.updates[0]!.viewers).toBe(0);
		await until(() => viewer.connection.transport === "socket");
		await publish(share, 5);
		await until(() => viewer.updates.length === 2);
		expect(viewer.updates.map((update) => update.payload.seq)).toEqual([4, 5]);
		viewer.connection.close();
	});

	it("skips positions that are not newer than the one shown", async () => {
		const share = await createShare((await addMember()).key);
		const viewer = follow(share.secret);
		await until(() => viewer.connection.transport === "socket");
		// The relay orders by the outer number; the viewer trusts the one inside the envelope.
		const post = async (outer: number, inner: number) =>
			call("POST", `/api/v1/shares/${share.id}/updates`, {
				bearer: share.writeToken,
				json: { seq: outer, ...(await encryptUpdate(share.key, share.id, position(inner))) },
			});
		await post(1, 10);
		await post(2, 9);
		await post(3, 10);
		await post(4, 11);
		await until(() => viewer.updates.length === 2);
		expect(viewer.updates.map((update) => update.payload.seq)).toEqual([10, 11]);
		viewer.connection.close();
	});

	it("ends when the share is stopped, and says why", async () => {
		const share = await createShare((await addMember()).key);
		await publish(share, 1);
		const viewer = follow(share.secret);
		await until(() => viewer.connection.transport === "socket" && viewer.updates.length === 1);
		await call("DELETE", `/api/v1/shares/${share.id}`, { bearer: share.writeToken });
		await until(() => viewer.connection.state === "ended");
		expect(viewer.connection.endReason).toBe("stopped");
		expect(viewer.states).toEqual(["live", "ended"]);
		expect(viewer.connection.transport).toBeNull();
		// Nothing more happens afterwards.
		viewer.connection.refresh();
		await new Promise((resolve) => setTimeout(resolve, 80));
		expect(viewer.states).toEqual(["live", "ended"]);
	});

	it("reports a position it cannot decrypt, and recovers with the next good one", async () => {
		const share = await createShare((await addMember()).key);
		const viewer = follow(share.secret);
		await until(() => viewer.connection.transport === "socket");
		const stranger = await deriveShare(newSecret());
		const post = (seq: number, sealed: { iv: string; ct: string }) =>
			call("POST", `/api/v1/shares/${share.id}/updates`, {
				bearer: share.writeToken,
				json: { seq, ...sealed },
			});
		await post(1, await encryptUpdate(stranger.key, share.id, position(1)));
		await until(() => viewer.connection.state === "bad_key");
		expect(viewer.updates).toEqual([]);
		await publish(share, 2);
		await until(() => viewer.connection.state === "live");
		expect(viewer.updates.map((update) => update.payload.seq)).toEqual([2]);
		expect(viewer.states).toEqual(["live", "bad_key", "live"]);
		viewer.connection.close();
	});

	it("polls when WebSockets do not get through", async () => {
		const share = await createShare((await addMember()).key);
		await publish(share, 1);
		const viewer = follow(share.secret, { sockets: () => false });
		await until(() => viewer.updates.length === 1);
		expect(viewer.connection.transport).toBe("polling");
		expect(viewer.connection.state).toBe("live");
		await publish(share, 2);
		await until(() => viewer.updates.length === 2);
		await until(() => viewer.wires.opened.length >= 3);
		expect(viewer.connection.transport).toBe("polling");
		expect(viewer.states).toEqual(["live"]);

		await call("DELETE", `/api/v1/shares/${share.id}`, { bearer: share.writeToken });
		await until(() => viewer.connection.state === "ended");
		// Without the socket nobody said why.
		expect(viewer.connection.endReason).toBeNull();
	});

	it("comes back after the connection drops", async () => {
		const share = await createShare((await addMember()).key);
		let allowed = true;
		const viewer = follow(share.secret, { sockets: () => allowed });
		await until(() => viewer.connection.transport === "socket");
		allowed = false;
		viewer.wires.opened[0]!.drop();
		expect(viewer.connection.state).toBe("reconnecting");
		// Polling takes over while the socket cannot be reopened.
		await until(
			() => viewer.connection.state === "live" && viewer.connection.transport === "polling",
		);
		await publish(share, 1);
		await until(() => viewer.updates.length === 1);
		allowed = true;
		await until(() => viewer.connection.transport === "socket");
		await publish(share, 2);
		await until(() => viewer.updates.length === 2);
		expect(viewer.states).toEqual(["live", "reconnecting", "live"]);
		viewer.connection.close();
	});

	it("is silent after close()", async () => {
		const share = await createShare((await addMember()).key);
		const viewer = follow(share.secret);
		await until(() => viewer.connection.transport === "socket");
		viewer.connection.close();
		await publish(share, 1);
		await new Promise((resolve) => setTimeout(resolve, 80));
		expect(viewer.updates).toEqual([]);
		expect(viewer.states).toEqual(["live"]);
	});
});

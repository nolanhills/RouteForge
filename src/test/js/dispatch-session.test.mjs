import assert from "node:assert/strict";
import {test} from "node:test";
import {DispatchSession} from "../../main/resources/static/js/dispatch-session.js";
import {newIncidents} from "../../main/resources/static/js/dispatch-incidents.js";

const state = (status, elapsedMillis = 0, speed = 1) => ({status, elapsedMillis, speed});
const ready = state("READY");
const opened = id => ({id, scenario: {planId: id}, snapshot: ready});
const nextTask = () => new Promise(resolve => setImmediate(resolve));

function fixture(reply) {
    const calls = [];
    const snapshots = [];
    const errors = [];
    const timers = new Map();
    const session = new DispatchSession({
        request: async (path, options) => {
            calls.push({path, ...options});
            return reply(path, options);
        },
        onLoad() {},
        onSnapshot(snapshot) { snapshots.push(snapshot); },
        onBusy() {},
        onError(error) { errors.push(error.message); },
        schedule(callback, delay) {
            const timer = Symbol();
            timers.set(timer, {callback, delay});
            return timer;
        },
        cancel(timer) { timers.delete(timer); }
    });
    function tick() {
        const [timer, task] = timers.entries().next().value;
        timers.delete(timer);
        task.callback();
    }
    return {session, calls, snapshots, errors, timers, tick};
}

test("uses server snapshots for time, cancels polling while paused, and stops when completed", async () => {
    const running = state("RUNNING", 0, 30);
    const paused = state("PAUSED", 9500, 30);
    const resumed = state("RUNNING", 9500, 30);
    const done = state("COMPLETED", 15000, 30);
    const {session, snapshots, timers, tick} = fixture((path, {payload} = {}) => {
        if (path === "/simulations") return opened("shift");
        if (path.endsWith("/commands")) return {START: running, PAUSE: paused, RESUME: resumed, RESET: ready}[payload.command];
        return done;
    });
    await session.load("plan");
    assert.equal(timers.size, 0);
    await session.command("START");
    assert.equal(timers.size, 1);
    await session.command("PAUSE");
    assert.equal(timers.size, 0);
    await session.command("RESUME");
    tick();
    await nextTask();
    assert.equal(timers.size, 0);
    await session.command("RESET");
    assert.deepEqual(snapshots, [ready, running, paused, resumed, done, ready]);
});

test("rejects double actions and ignores a poll returned after a newer command", async () => {
    let releasePoll;
    const running = state("RUNNING", 0);
    const paused = state("PAUSED", 100);
    const {session, calls, snapshots, timers, tick} = fixture((path, {payload} = {}) => {
        if (path === "/simulations") return opened("shift");
        if (path.endsWith("/commands")) return payload.command === "START" ? running : paused;
        return new Promise(resolve => { releasePoll = resolve; });
    });
    await session.load("plan");
    await Promise.all([session.command("START"), session.command("START")]);
    assert.equal(calls.filter(call => call.payload?.command === "START").length, 1);
    tick();
    await session.command("PAUSE");
    assert.equal(calls[2].signal.aborted, true);
    releasePoll(state("RUNNING", 50));
    await nextTask();
    assert.deepEqual(snapshots, [ready, running, paused]);
    assert.equal(timers.size, 0);
});

test("releases active and late-created sessions when leaving the workspace", async () => {
    let finishLoading;
    const {session, calls, snapshots, timers} = fixture((path, {method, payload} = {}) => {
        if (method === "DELETE") return;
        if (payload.planId === "first") return opened("first");
        return new Promise(resolve => { finishLoading = resolve; });
    });
    await session.load("first");
    const second = session.load("second");
    session.clear(false);
    finishLoading(opened("second"));
    await second;
    assert.deepEqual(calls.filter(call => call.method === "DELETE").map(call => [call.path, call.keepalive]),
        [["/simulations/first", true], ["/simulations/second", true]]);
    assert.deepEqual(snapshots, [ready]);
    assert.equal(timers.size, 0);
});

test("backs off failed polls and clears an expired simulation", async () => {
    let failedOnce = false;
    const {session, snapshots, errors, timers, tick} = fixture((path, {method} = {}) => {
        if (method === "DELETE") return;
        if (path === "/simulations") return opened("shift");
        if (path.endsWith("/commands")) return state("RUNNING");
        if (!failedOnce) {
            failedOnce = true;
            throw new Error("Connection unavailable");
        }
        throw Object.assign(new Error("Shift expired"), {status: 404});
    });
    await session.load("plan");
    await session.command("START");
    tick();
    await nextTask();
    assert.equal([...timers.values()][0].delay, 1500);
    tick();
    await nextTask();
    assert.deepEqual(errors, ["Connection unavailable", "This simulation is no longer available. Load the optimized plan again."]);
    assert.equal(snapshots.at(-1), null);
    assert.equal(timers.size, 0);
});

test("uses server-confirmed incident settings and sends seed overrides without rounding", async () => {
    const configured = {...ready, preset: "STRESS_TEST", seed: "-9223372036854775808"};
    const generated = {...configured, seed: "9223372036854775807"};
    const {session, calls, snapshots, timers} = fixture((path, {payload} = {}) => {
        if (path === "/simulations") return opened("shift");
        return payload.command === "NEW_SEED" ? generated : configured;
    });
    await session.load("plan");
    assert.equal(await session.command("CONFIGURE_INCIDENTS", {preset: configured.preset, seed: configured.seed}), true);
    assert.equal(await session.command("NEW_SEED"), true);
    assert.deepEqual(calls.slice(1).map(call => call.payload), [
        {command: "CONFIGURE_INCIDENTS", preset: "STRESS_TEST", seed: "-9223372036854775808"},
        {command: "NEW_SEED"}
    ]);
    assert.deepEqual(snapshots, [ready, configured, generated]);
    assert.equal(timers.size, 0);
});

test("announces an incident once across polls and allows notifications again after reset", () => {
    const active = {id: 1, status: "ACTIVE"};
    const resolved = {...active, status: "RESOLVED"};
    const next = {id: 2, status: "REQUIRES_INTERVENTION"};
    assert.deepEqual(newIncidents([active], []), [active]);
    assert.deepEqual(newIncidents([{...active}], [active]), []);
    assert.deepEqual(newIncidents([resolved], [active]), []);
    assert.deepEqual(newIncidents([resolved, next], [resolved]), [next]);
    assert.deepEqual(newIncidents([active], []), [active]);
});

test("previews and cancels without advancing the clock or replacing the current snapshot", async () => {
    const paused = {...state("PAUSED", 15000), revision: 8};
    const preview = {id: "transfer", revision: 8};
    const {session, calls, snapshots, timers} = fixture((path, {payload} = {}) => {
        if (path === "/simulations") return opened("shift");
        if (path.endsWith("/preview")) return preview;
        if (path.endsWith("/cancel") || payload.command === "PAUSE") return paused;
        return state("RUNNING");
    });
    await session.load("plan");
    await session.command("START");
    assert.equal(await session.previewIntervention({action: "REASSIGN"}), undefined);
    await session.command("PAUSE");
    const change = {action: "REASSIGN", sourceDriverId: "a", receivingDriverId: "b", deliveryIds: ["two", "one"]};
    const results = await Promise.all([session.previewIntervention(change), session.previewIntervention(change)]);
    assert.deepEqual(results, [preview, undefined]);
    assert.equal(snapshots.at(-1), paused);
    assert.equal(snapshots.length, 3);
    assert.equal(await session.finishIntervention("cancel", preview), true);
    assert.deepEqual(calls.slice(-2).map(call => [call.path.split("/").at(-1), call.payload]), [
        ["preview", {...change, revision: 8}], ["cancel", {previewId: "transfer", revision: 8}]
    ]);
    assert.equal(session.snapshot, paused);
    assert.equal(timers.size, 0);
});

test("uses the preview revision for confirmation and resynchronizes stale workflows", async () => {
    const current = {...state("INTERVENTION_REQUIRED", 15000), revision: 9};
    const stale = {id: "transfer", revision: 8};
    const {session, calls, errors, timers} = fixture((path, {method} = {}) => {
        if (path === "/simulations") return {...opened("shift"), snapshot: current};
        if (method === "POST") throw Object.assign(new Error("The preview is stale."), {status: 409});
        return current;
    });
    await session.load("plan");
    const modalErrors = [];
    assert.equal(await session.finishIntervention("confirm", stale, error => modalErrors.push(error.message)), undefined);
    await nextTask();
    assert.deepEqual(calls[1].payload, {previewId: "transfer", revision: 8});
    assert.equal(calls[2].path, "/simulations/shift");
    assert.equal(session.snapshot, current);
    assert.deepEqual(modalErrors, ["The preview is stale."]);
    assert.deepEqual(errors, []);
    assert.equal(timers.size, 0);
});

test("requests only an explicit optimization on a paused revision and approves via the existing confirmation", async () => {
    const paused = {...state("PAUSED", 20000), revision: 12};
    const preview = {id: "optimization", revision: 12, mode: "REOPTIMIZE_FLEET"};
    const applied = {...paused, revision: 13};
    const {session, calls, snapshots, timers} = fixture((path, {payload} = {}) => {
        if (path === "/simulations") return opened("shift");
        if (path.endsWith("/optimization")) return preview;
        if (path.endsWith("/confirm")) return applied;
        return payload.command === "PAUSE" ? paused : state("RUNNING");
    });
    await session.load("plan");
    await session.command("START");
    const mode = "REOPTIMIZE_FLEET";
    assert.equal(await session.previewOptimization(mode), undefined);
    await session.command("PAUSE");
    assert.equal(calls.some(call => call.path.endsWith("/optimization")), false);
    assert.deepEqual(await Promise.all([session.previewOptimization(mode), session.previewOptimization(mode)]),
        [preview, undefined]);
    assert.equal(snapshots.at(-1), paused);
    assert.equal(await session.finishIntervention("confirm", preview), true);
    assert.deepEqual(calls.slice(-2).map(call => [call.path.split("/").at(-1), call.payload]), [
        ["optimization", {mode, revision: paused.revision}],
        ["confirm", {previewId: preview.id, revision: preview.revision}]
    ]);
    assert.equal(session.snapshot, applied);
    assert.equal(timers.size, 0);
});

test("watches a pending recommendation with snapshot reads only", async () => {
    const paused = {...state("PAUSED", 20_000), revision: 12, pendingPreviewId: "optimization"};
    const expired = {...paused, pendingPreviewId: null};
    const {session, calls, timers, tick} = fixture(path => path === "/simulations"
        ? {...opened("shift"), snapshot: paused} : expired);
    await session.load("plan");
    session.watchRecommendation(true);
    assert.equal(timers.size, 1);
    tick();
    await nextTask();
    assert.equal(session.snapshot, expired);
    assert.equal(calls.at(-1).path, "/simulations/shift");
    assert.ok(calls.at(-1).signal);
    session.watchRecommendation(false);
    assert.equal(timers.size, 0);
});

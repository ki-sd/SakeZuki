import assert from "node:assert/strict";
import {readFileSync} from "node:fs";
import {test} from "node:test";
import vm from "node:vm";
import ts from "typescript";

const source = readFileSync(new URL("../components/sake/managed-image-request.ts", import.meta.url), "utf8");
const {outputText} = ts.transpileModule(source, {compilerOptions: {module: ts.ModuleKind.CommonJS}});

function loadQueue() {
    const exports = {};
    vm.runInNewContext(outputText, {exports, AbortController, performance, queueMicrotask, setTimeout, clearTimeout});
    return exports.loadManagedImage;
}

const tick = () => new Promise(resolve => setImmediate(resolve));

test("managed image work holds three live slots and retires aborted queued work", async () => {
    const load = loadQueue();
    const starts = [], releases = [];
    const controllers = Array.from({length: 5}, () => new AbortController());
    const requests = controllers.map((controller, index) => load(controller.signal, () => {
        starts.push(index);
        return new Promise(resolve => { releases[index] = resolve; });
    }).catch(() => undefined));

    try {
        await tick();
        assert.deepEqual(starts, [0, 1, 2]);
        controllers[3].abort();
        await tick();
        assert.deepEqual(starts, [0, 1, 2]);
        releases[1]({status: 404});
        await tick();
        assert.deepEqual(starts, [0, 1, 2, 4]);
    } finally {
        for (const controller of controllers) controller.abort();
        for (const release of releases) release?.({status: 404});
        await Promise.all(requests);
    }
});

test("managed image work bounds the backlog and releases it on cancellation", async () => {
    const load = loadQueue();
    const active = Array.from({length: 3}, () => new AbortController());
    const pending = Array.from({length: 48}, () => new AbortController());
    const releases = [];
    let starts = 0;
    const run = controller => load(controller.signal, () => {
        starts++;
        return new Promise(resolve => { releases.push(resolve); });
    }).catch(() => undefined);

    const requests = active.map(run);
    try {
        await tick();
        requests.push(...pending.map(run));
        await assert.rejects(load(new AbortController().signal, () => assert.fail("queue exceeded")), /queue is full/);
        for (const controller of pending) controller.abort();
        assert.equal(starts, 3);
        releases[2]({status: 404});
        await load(new AbortController().signal, async () => { starts++; return {status: 404}; });
        assert.equal(starts, 4);
    } finally {
        for (const controller of [...active, ...pending]) controller.abort();
        for (const release of releases) release({status: 404});
        await Promise.all(requests);
    }
});

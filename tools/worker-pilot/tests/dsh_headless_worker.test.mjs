/* SPDX-License-Identifier: MIT */
import test from "node:test";
import assert from "node:assert/strict";
import { mkdir, readFile, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { pathToFileURL } from "node:url";
import { PassThrough } from "node:stream";
import { fixture } from "./dsh_job_binding.test.mjs";

const manifest = JSON.parse(await readFile(process.env.DSH_TEST_MANIFEST, "utf8"));
const modules = Object.fromEntries(await Promise.all(Object.entries(manifest.modules).map(async ([name, entry]) =>
    [name, await import(pathToFileURL(entry.path))])));
const { run } = await import(pathToFileURL(join(process.env.DSH_TEST_RUNTIME, "dsh_headless_worker.mjs")));
const { JobBinding } = await import(pathToFileURL(join(process.env.DSH_TEST_RUNTIME, "dsh_job_binding.mjs")));

async function world(f, respond) {
    const root = join(process.env.DSH_TEST_OUTPUT, `case-${crypto.randomUUID()}`);
    await mkdir(root);
    f.value.controller.output_directory = root;
    const bootstrapPath = join(root, "bootstrap.json");
    await writeFile(bootstrapPath, JSON.stringify(f.value));
    const ctx = new modules.cordis.Context();
    const fibers = [];
    const toolConfig = modules.native_executor ? {} : { mode: "native" };
    for (const [name, config] of [
        ["session", undefined], ["session_projection", undefined], ["agent", undefined], ["llm", undefined],
        ["tools", toolConfig], ["system_prompt", { personaPrefix: "Ambient persona that must be suppressed" }],
        ["default_model", { provider: "zai-coding-plan", model: "glm-5.3-flash", reasoningEffort: "high" }],
        ["loop", { agents: [], maxParallelToolCalls: 1 }],
    ]) fibers.push(ctx.plugin(modules[name].default, config));
    if (modules.native_executor) fibers.push(ctx.plugin(modules.native_executor));
    await Promise.all(fibers.map(fiber => fiber.await()));
    const runnerOwner = ctx.plugin({ name: "synthetic-headless-owner", apply() {} });
    await runnerOwner.await();
    const requests = [];
    class FakeProvider extends modules.llm.LlmAdapter {
        async resolveModel(provider, model) {
            return { provider, id: model, name: model, reasoning: { efforts: [{ id: "high", name: "high" }], defaultEffort: "high" } };
        }
        async *stream(options) {
            requests.push(options);
            yield* respond(options, requests.length);
        }
    }
    ctx.llm.registerAdapter(["zai-coding-plan"], new FakeProvider());
    const stdout = [];
    const trace = [];
    const errors = [];
    let sessionSnapshot;
    ctx.on("agent/disposed", () => { trace.push("disposed"); });
    ctx.on("agent/error", ({ error }) => { errors.push({ name: error?.name, message: error?.message, stack: error?.stack }); });
    ctx.on("session/disposed", session => { sessionSnapshot = session.snapshotEvents(); });
    const originalCall = f.host.call.bind(f.host);
    f.host.call = async (service, args) => {
        if (service === "worker_finalize") {
            assert.equal(trace.includes("disposed"), true, "Agent disposal must precede finalization");
            trace.push("finalize");
        }
        return originalCall(service, args);
    };
    const stdin = new PassThrough();
    const io = {
        stdin,
        stdout: { write(value) { stdout.push(String(value)); } },
        stderr: { write(value) { stdout.push(String(value)); } },
        exit(code) { trace.push(`exit-${code}`); },
        async openBinding(path, options) {
            assert.equal(path, bootstrapPath);
            const binding = new JobBinding(f.value, path, f.host, options.event);
            await binding.initialize();
            return binding;
        },
    };
    return { ctx, requests, stdin, stdout, trace, errors, root, bootstrapPath,
        session: () => sessionSnapshot,
        start: () => run(runnerOwner.ctx, { jobBootstrap: bootstrapPath, json: true }, io),
        async close() {
            stdin.destroy();
            await ctx.fiber.dispose();
            const evidence = JSON.stringify({ requests, stdout, trace, errors, sessionSnapshot }, null, 2)
                .replaceAll(f.value.capability, "<REDACTED_SYNTHETIC_CAPABILITY>").replaceAll(bootstrapPath, "<PRIVATE_BOOTSTRAP>");
            await writeFile(join(root, "sdk-evidence.json"), evidence + "\n");
        } };
}

async function* content(blocks) {
    for (const [index, block] of blocks.entries()) yield { type: "block-end", index, block };
    yield { type: "finish", reason: { kind: "stop" } };
}
const native = id => ({ type: "tool-call", id, name: "native", arguments: "{}" });

function assertPrivateDurableChannelsAbsent(w, forbidden) {
    const normalize = value => value.toLowerCase().replace(/[\\/]+/g, "/");
    for (const event of w.session().filter(event => event.type.startsWith("assistant/"))) {
        const stream = event.data.stream ?? [];
        const chunks = modules.llm.expandAssistantStream(stream).map(value => value.chunk);
        const channels = [modules.llm.joinAssistantStreamText(stream),
            chunks.filter(chunk => chunk.type === "reasoning-delta").map(chunk => chunk.text).join("")];
        const ended = chunks.filter(chunk => chunk.type === "block-end").map(chunk => chunk.block);
        for (const type of ["text", "reasoning"]) {
            channels.push(ended.filter(block => block.type === type).map(block => block.text).join(""));
        }
        const calls = new Map();
        for (const chunk of chunks.filter(chunk => chunk.type === "tool-call-delta")) {
            const key = JSON.stringify([chunk.index, chunk.id]);
            calls.set(key, (calls.get(key) ?? "") + chunk.argumentsDelta);
        }
        for (const channel of [...channels, ...calls.values()]) {
            assert.equal(normalize(channel).includes(normalize(forbidden)), false, "Durable SDK channel retained a private value");
        }
    }
    const projected = w.stdout.join("").trim().split("\n").filter(Boolean).map(line => JSON.parse(line));
    for (const type of ["text", "thinking"]) {
        const channel = projected.filter(event => event.type === type).map(event => event.text).join("");
        assert.equal(normalize(channel).includes(normalize(forbidden)), false, "Projected SDK channel retained a private value");
    }
}

test("real DSH loop receives exact prepared context and exact ordinary error text, then completes", async () => {
    const f = fixture();
    f.host.outcome = { ok: false, code: "EXPECTED", message: "Ordinary error", data: [null, { n: null }] };
    const w = await world(f, (options, number) => content(number === 1 ? [native("model-native")]
        : [{ type: "text", text: "Handled the ordinary error" }]));
    try {
        let ambientExecuted = 0;
        w.ctx.tools.register({ name: "ambient_filesystem", description: "Forbidden ambient tool", parameters: { type: "object" },
            output: { schema: {}, render: () => [] }, async execute() { ambientExecuted++; return {}; } });
        w.ctx.systemPrompt.context({ name: "synthetic-ambient-context", order: 1, text: "Foreign runtime snapshot" });
        const result = await w.start();
        assert.equal(result.candidate_status, "COMPLETED", JSON.stringify({ result, errors: w.errors }));
        assert.equal(result.finalize_acknowledged, true);
        assert.equal(w.requests.length, 2);
        assert.equal(w.requests[0].messages[0].content[0].text, "Host {{literal}} system");
        assert.equal(w.requests[0].messages[1].content[0].text, f.catalog.prepared_messages[1].content);
        assert.equal(w.requests[0].tools.length, 1);
        assert.equal(w.requests[0].messages.length, 2);
        assert.equal(w.requests[1].messages.find(message => message.role === "tool").content[0].text, JSON.stringify(f.host.outcome));
        assert.equal(ambientExecuted, 0);
        assert.deepEqual(w.trace, ["disposed", "finalize", "exit-0"]);
        assert.equal(w.stdout.join("").includes(f.value.capability), false);
    } finally { await w.close(); }
});

test("a real DSH pre-step context injection is rejected before the fake provider", async () => {
    const f = fixture();
    const w = await world(f, () => content([{ type: "text", text: "Must never run" }]));
    w.ctx.on("agent/pre-step", async (_payload, next) => {
        const decision = await next();
        return { ...decision, messages: [...decision.messages, modules.llm.createUserMessage({
            content: [{ type: "text", text: "Synthetic ambient user context" }], source: { kind: "user" }
        })] };
    });
    try {
        const result = await w.start();
        assert.equal(result.candidate_status, "FAILED");
        assert.equal(w.requests.length, 0);
        assert.equal(f.host.dispatches, 0);
        assert.equal(w.errors.some(error => error.message === "AMBIENT_CONTEXT_REJECTED"), true);
    } finally { await w.close(); }
});

test("real DSH batch control denies dependent bodies and never starts another model request", async () => {
    for (const ok of [true, false]) {
        const f = fixture({ control: true });
        f.host.outcome = { ok, code: "CONTROL", message: "Return to host", data: { question: "Host-owned question" } };
        const w = await world(f, () => content([native("control"), native("dependent")]));
        try {
            const result = await w.start();
            assert.equal(f.host.dispatches, 1);
            assert.equal(w.requests.length, 1);
            assert.equal(result.candidate_status, ok ? "COMPLETED" : "FAILED");
            assert.equal(result.finalize_acknowledged, true);
            assert.equal(f.host.finals[0].candidate_text, "Return to host");
        } finally { await w.close(); }
    }
});

test("EOF during a real loop's pending fake provider waits for provider settlement and disposal", async () => {
    const f = fixture();
    const started = Promise.withResolvers();
    const released = Promise.withResolvers();
    const w = await world(f, async function* () {
        started.resolve();
        await released.promise;
        yield* content([{ type: "text", text: "Late settled response" }]);
    });
    try {
        const running = w.start();
        await Promise.race([started.promise, running.then(result => { throw new Error(JSON.stringify({ result, errors: w.errors })); })]);
        w.stdin.end();
        await new Promise(resolveWait => setTimeout(resolveWait, 20));
        assert.equal(f.host.finals.length, 0);
        assert.equal(w.trace.includes("disposed"), false);
        released.resolve();
        const result = await running;
        assert.equal(result.candidate_status, "FAILED");
        assert.equal(result.termination_reason, "cancelled");
        assert.equal(result.finalize_acknowledged, true);
        assert.equal(w.trace.indexOf("disposed") < w.trace.indexOf("finalize"), true);
        assert.equal(w.trace.at(-1), "exit-0");
    } finally { released.resolve(); await w.close(); }
});

test("EOF during native work waits for its actual settlement", async () => {
    const f = fixture();
    f.host.blocked = Promise.withResolvers();
    const started = Promise.withResolvers();
    const originalCall = f.host.call.bind(f.host);
    f.host.call = async (service, args) => {
        const result = originalCall(service, args);
        if (service === "worker_call" && args.action === "dispatch") started.resolve();
        return result;
    };
    const w = await world(f, () => content([native("pending-native")]));
    try {
        const running = w.start();
        await Promise.race([started.promise, running.then(result => { throw new Error(JSON.stringify({ result, errors: w.errors })); })]);
        w.stdin.end();
        await new Promise(resolveWait => setTimeout(resolveWait, 20));
        assert.equal(f.host.finals.length, 0);
        f.host.blocked.resolve(f.host.response({ call_id: "call-1" }));
        const result = await running;
        assert.equal(result.termination_reason, "cancelled");
        assert.equal(result.native_calls, 1);
        assert.equal(result.finalize_acknowledged, true);
    } finally { f.host.blocked.resolve(f.host.response({ call_id: "call-1" })); await w.close(); }
});

test("private fake capability echoed across deltas is rejected before durable DSH session or events", async () => {
    const f = fixture();
    const w = await world(f, async function* () {
        yield { type: "text-delta", index: 0, text: f.value.capability.slice(0, 32) };
        yield { type: "text-delta", index: 0, text: f.value.capability.slice(32) };
        yield { type: "finish", reason: { kind: "stop" } };
    });
    try {
        const result = await w.start();
        assert.equal(result.candidate_status, "FAILED");
        assert.equal(JSON.stringify(w.session()).includes(f.value.capability), false);
        assert.equal(w.stdout.join("").includes(f.value.capability), false);
        assert.equal(JSON.stringify(f.host.finals).includes(f.value.capability), false);
    } finally { await w.close(); }
});

for (const [name, channel, privateValue] of [
    ["capability across text blocks", "text", (f, _w) => f.value.capability],
    ["capability across reasoning blocks", "reasoning", (f, _w) => f.value.capability],
    ["bootstrap path across text blocks", "text", (_f, w) => w.bootstrapPath],
]) {
    test(`private ${name} is rejected before durable messages and projected events`, async () => {
        const f = fixture();
        const w = await world(f, () => {
            const value = privateValue(f, w);
            const middle = Math.floor(value.length / 2);
            return content([{ type: channel, text: value.slice(0, middle) },
                { type: channel, text: value.slice(middle) }]);
        });
        try {
            const result = await w.start();
            assertPrivateDurableChannelsAbsent(w, privateValue(f, w));
            const normalize = value => value.toLowerCase().replace(/[\\/]+/g, "/");
            const forbidden = normalize(privateValue(f, w));
            const assistantEvents = w.session().filter(event => event.type.startsWith("assistant/"));
            const messageBlocks = assistantEvents.flatMap(event => event.data.message?.content ?? []);
            const streamBlocks = assistantEvents.flatMap(event =>
                modules.llm.assembleAssistantStream(event.data.stream ?? []).blocks());
            const projected = w.stdout.join("").trim().split("\n").filter(Boolean).map(line => JSON.parse(line))
                .map(event => event.type === "thinking" ? { ...event, type: "reasoning" } : event);
            for (const blocks of [messageBlocks, streamBlocks, projected]) {
                for (const type of ["text", "reasoning"]) {
                    const joined = blocks.filter(block => block.type === type).map(block => block.text).join("");
                    assert.equal(normalize(joined).includes(forbidden), false, `${type} channel persisted a private value`);
                }
            }
            assert.equal(result.candidate_status, "FAILED");
            assert.equal(result.finalize_acknowledged, true);
            assert.equal(w.requests.length, 1);
            assert.equal(f.host.dispatches, 0);
            assert.equal(f.host.finals[0].candidate_status, "FAILED");
            assert.equal(normalize(JSON.stringify(f.host.finals)).includes(forbidden), false);
        } finally { await w.close(); }
    });
}

test("private value assembled inside one tool call is rejected before durable chunks or native work", async () => {
    const f = fixture();
    const w = await world(f, async function* () {
        yield { type: "tool-call-delta", index: 0, id: "private-call", name: "native",
            argumentsDelta: '{"value":"' + f.value.capability.slice(0, 32) };
        yield { type: "tool-call-delta", index: 0, id: "private-call",
            argumentsDelta: f.value.capability.slice(32) + '"}' };
        yield { type: "finish", reason: { kind: "stop" } };
    });
    try {
        const result = await w.start();
        assert.equal(result.candidate_status, "FAILED");
        assert.equal(result.finalize_acknowledged, true);
        assert.equal(w.requests.length, 1);
        assert.equal(f.host.dispatches, 0);
        assert.equal(w.session().filter(event => event.type.startsWith("assistant/"))
            .every(event => (event.data.stream ?? []).length === 0), true);
        assert.equal(JSON.stringify(f.host.finals).includes(f.value.capability), false);
    } finally { await w.close(); }
});

test("separate tool calls retain independent argument objects", async () => {
    const f = fixture();
    const w = await world(f, (_options, number) => content(number === 1
        ? [{ ...native("first"), arguments: JSON.stringify({ value: f.value.capability.slice(0, 32) }) },
            { ...native("second"), arguments: JSON.stringify({ value: f.value.capability.slice(32) }) }]
        : [{ type: "text", text: "Independent calls completed" }]));
    try {
        const result = await w.start();
        assert.equal(result.candidate_status, "COMPLETED");
        assert.equal(result.finalize_acknowledged, true);
        assert.equal(w.requests.length, 2);
        assert.equal(f.host.dispatches, 2);
    } finally { await w.close(); }
});

for (const type of ["text", "reasoning"]) {
    for (const position of ["before", "after"]) {
        test(`private ${type} deltas ${position} an overriding block end stay outside durable SDK channels`, async () => {
            const f = fixture();
            const w = await world(f, async function* () {
                const end = { type: "block-end", index: 0, block: { type, text: "Safe final block" } };
                if (position === "after") yield end;
                yield { type: `${type}-delta`, index: 0, text: f.value.capability.slice(0, 32) };
                yield { type: `${type}-delta`, index: 0, text: f.value.capability.slice(32) };
                if (position === "before") yield end;
                yield { type: "finish", reason: { kind: "stop" } };
            });
            try {
                const result = await w.start();
                assertPrivateDurableChannelsAbsent(w, f.value.capability);
                assert.equal(result.candidate_status, "FAILED");
                assert.equal(result.finalize_acknowledged, true);
                assert.equal(w.requests.length, 1);
                assert.equal(f.host.dispatches, 0);
                assert.equal(JSON.stringify(f.host.finals).includes(f.value.capability), false);
            } finally { await w.close(); }
        });
    }
}

for (const mode of ["max-tokens", "after-block-end"]) {
    test(`private raw tool arguments ${mode} stay outside durable SDK channels`, async () => {
        const f = fixture();
        const w = await world(f, async function* (_options, number) {
            if (number > 1) { yield* content([{ type: "text", text: "Safe follow-up" }]); return; }
            if (mode === "after-block-end") yield { type: "block-end", index: 0, block: native("private-call") };
            yield { type: "tool-call-delta", index: 0, id: "private-call", name: "native",
                argumentsDelta: '{"value":"' + f.value.capability.slice(0, 32) };
            yield { type: "tool-call-delta", index: 0, id: "private-call", argumentsDelta: f.value.capability.slice(32) + '"}' };
            yield { type: "finish", reason: { kind: mode === "max-tokens" ? "max-tokens" : "stop" } };
        });
        try {
            const result = await w.start();
            assertPrivateDurableChannelsAbsent(w, f.value.capability);
            assert.equal(result.candidate_status, "FAILED");
            assert.equal(result.finalize_acknowledged, true);
            assert.equal(w.requests.length, 1);
            assert.equal(f.host.dispatches, 0);
            assert.equal(JSON.stringify(f.host.finals).includes(f.value.capability), false);
        } finally { await w.close(); }
    });
}

test("private path in ignored late deltas stays outside durable SDK channels", async () => {
    const f = fixture();
    const w = await world(f, async function* () {
        yield { type: "block-end", index: 0, block: { type: "text", text: "Safe final block" } };
        const middle = Math.floor(w.bootstrapPath.length / 2);
        yield { type: "text-delta", index: 0, text: w.bootstrapPath.slice(0, middle) };
        yield { type: "text-delta", index: 0, text: w.bootstrapPath.slice(middle) };
        yield { type: "finish", reason: { kind: "stop" } };
    });
    try {
        const result = await w.start();
        assertPrivateDurableChannelsAbsent(w, w.bootstrapPath);
        assert.equal(result.candidate_status, "FAILED");
        assert.equal(result.finalize_acknowledged, true);
        assert.equal(w.requests.length, 1);
        assert.equal(f.host.dispatches, 0);
    } finally { await w.close(); }
});

test("private text in duplicate ignored block ends stays outside durable SDK channels", async () => {
    const f = fixture();
    const w = await world(f, async function* () {
        for (const text of ["Safe final block", f.value.capability.slice(0, 32), f.value.capability.slice(32)]) {
            yield { type: "block-end", index: 0, block: { type: "text", text } };
        }
        yield { type: "finish", reason: { kind: "stop" } };
    });
    try {
        const result = await w.start();
        assertPrivateDurableChannelsAbsent(w, f.value.capability);
        assert.equal(result.candidate_status, "FAILED");
        assert.equal(result.finalize_acknowledged, true);
        assert.equal(w.requests.length, 1);
        assert.equal(f.host.dispatches, 0);
    } finally { await w.close(); }
});

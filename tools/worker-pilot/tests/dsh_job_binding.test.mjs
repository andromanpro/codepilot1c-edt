/* SPDX-License-Identifier: MIT */
import test from "node:test";
import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import { join } from "node:path";
import { pathToFileURL } from "node:url";

const { JobBinding, WorkerFailure, TransportUncertain, facadeTransport, gsonCanonical, sha256 } =
    await import(pathToFileURL(join(process.env.DSH_TEST_RUNTIME, "dsh_job_binding.mjs")));

export function fixture({ control = false, timeout = 5000, task = "Read bootstrap documentation" } = {}) {
    const value = { schema_version: 1, protocol_version: 1, job_id: randomUUID(), lease_id: randomUUID(), attempt: 1,
        capability: "c".repeat(64), specification_sha256: "a".repeat(64), catalog_sha256: "", deadline_epoch_ms: Date.now() + timeout,
        max_steps: 10, timeout_ms: timeout, controller: { kind: "dsh", model: "glm-5.3-flash", reasoning_effort: "high",
            network_route: "direct", billing: "subscription", profile_manifest_sha256: "b".repeat(64), output_directory: "" } };
    value.endpoint = `http://127.0.0.1:8766/worker/${value.job_id}/${value.lease_id}/mcp`;
    const catalog = { protocol_version: 1, job_id: value.job_id, lease_id: value.lease_id, attempt: 1,
        specification_sha256: value.specification_sha256, deadline_epoch_ms: value.deadline_epoch_ms, max_steps: 10, timeout_ms: timeout,
        prepared_messages: [{ role: "SYSTEM", content: "Host {{literal}} system" }, { role: "USER", content: task }],
        tools: [{ name: "native", description: "Assigned native", input_schema: { type: "object", properties: {}, additionalProperties: true },
            annotations: null, returns_control: control }] };
    const raw = JSON.stringify(catalog);
    value.catalog_sha256 = sha256(raw);
    const host = {
        calls: [], finals: [], dispatches: 0, lookups: 0, closed: false,
        outcome: { ok: true, code: "OK", message: "Done", data: null },
        pending: false, uncertain: false, missing: false, alwaysMissing: false, finalUncertain: false, badAck: false, badHash: false,
        blocked: undefined, neverAck: false,
        response(request) {
            const modelText = JSON.stringify(this.outcome);
            return { protocol_version: 1, call_id: request.call_id, state: "SETTLED", request_sha256: this.requestHash,
                tool_result: structuredClone(this.outcome), model_result_text: modelText,
                result_sha256: this.badHash ? "bad" : sha256(modelText),
                disposition: control || this.outcome.code === "RETURN_CONTROL" ? this.outcome.ok ? "RETURN_CONTROL" : "STOP_ERROR" : "CONTINUE" };
        },
        async call(service, args) {
            this.calls.push({ service, args: structuredClone(args) });
            if (service === "worker_catalog") return { catalog_json: raw, catalog_sha256: value.catalog_sha256 };
            if (service === "worker_finalize") {
                this.finals.push(structuredClone(args));
                if (this.neverAck) return new Promise(() => {});
                if (this.finalUncertain) { this.finalUncertain = false; throw new TransportUncertain(); }
                return { protocol_version: 1, finalization_id: this.badAck ? "wrong" : args.finalization_id, state: "ACKNOWLEDGED" };
            }
            if (args.action === "dispatch") {
                this.dispatches++;
                const claim = { ...args }; delete claim.protocol_version; delete claim.action;
                this.requestHash = sha256(gsonCanonical(claim));
                if (this.blocked) return this.blocked.promise;
                if (this.uncertain) { this.uncertain = false; throw new TransportUncertain(); }
            } else {
                this.lookups++;
                if (this.missing || this.alwaysMissing) { this.missing = false; throw new WorkerFailure("WORKER_CALL_NOT_FOUND"); }
            }
            const response = this.response(args);
            if (this.pending) { this.pending = false; response.state = "RUNNING"; }
            return response;
        },
        async close() { this.closed = true; },
    };
    const binding = new JobBinding(value, join(process.env.DSH_TEST_RUNTIME, "private-bootstrap.json"), host);
    return { binding, host, value, catalog, raw };
}
function execution(id = "model-1") { return { token: Symbol(id), callId: id, concludeTurn() { this.concluded = true; } }; }
const completed = { text: "Done", reason: { kind: "completed" } };

test("Gson claim canonicalization retains array nulls, omits object nulls, sorts integer-like keys and escapes HTML", () => {
    assert.equal(gsonCanonical({ "2": 2, "10": 10, omitted: null, array: [null, { z: null, a: "<>&='\u2028\u2029" }] }),
        '{"10":10,"2":2,"array":[null,{"a":"\\u003c\\u003e\\u0026\\u003d\\u0027\\u2028\\u2029"}]}');
});

test("catalog identity and exact prepared text are verified, ordinary bootstrap wording is allowed", async () => {
    const f = fixture();
    await f.binding.initialize();
    assert.equal(f.binding.task, "Read bootstrap documentation");
    assert.equal(f.binding.safeText("bootstrap config documentation"), true);
    assert.equal(f.binding.safeText(f.value.capability), false);
    assert.equal(f.binding.safeText(JSON.stringify({ nested: join(process.env.DSH_TEST_RUNTIME, "private-bootstrap.json") })), false);
    assert.equal(JSON.stringify(f.binding).includes(f.value.capability), false);
    await f.binding.close();
    assert.equal(f.host.closed, true);
});

test("catalog tamper is rejected before native admission", async () => {
    const f = fixture();
    f.value.catalog_sha256 = "d".repeat(64);
    await assert.rejects(f.binding.initialize(), /CATALOG_HASH_MISMATCH/);
    assert.equal(f.host.dispatches, 0);
});

test("pending and uncertain dispatch use only the original call identity", async () => {
    const f = fixture();
    f.host.uncertain = f.host.missing = f.host.pending = true;
    await f.binding.initialize();
    const result = await f.binding.invoke("native", { nullValue: null, array: [null, 2] }, execution());
    assert.equal(result.tool_result.ok, true);
    assert.equal(f.host.dispatches, 1);
    assert.equal(f.host.lookups, 3);
    assert.equal(f.host.calls.filter(call => call.service === "worker_call").every(call => call.args.call_id === "call-1"), true);
    await f.binding.close();
});

test("arbitrary data and ordinary native errors preserve exact text and continue", async () => {
    for (const data of [null, 5, "text", [null, {}], { nested: { nullable: null } }]) {
        const f = fixture();
        f.host.outcome = { ok: false, code: "EXPECTED", message: "Ordinary error", data };
        await f.binding.initialize();
        const result = await f.binding.invoke("native", {}, execution());
        assert.equal(result.model_result_text, JSON.stringify(f.host.outcome));
        assert.equal(f.binding.disposition, "CONTINUE");
        await f.binding.invoke("native", {}, execution("model-2"));
        assert.equal(f.host.dispatches, 2);
        await f.binding.close();
    }
});

test("both control dispositions close admission before dependent bodies and STOP_ERROR produces FAILED", async () => {
    for (const ok of [true, false]) {
        const f = fixture({ control: true });
        f.host.outcome.ok = ok;
        await f.binding.initialize();
        await f.binding.invoke("native", {}, execution());
        assert.equal(f.binding.disposition, ok ? "RETURN_CONTROL" : "STOP_ERROR");
        assert.equal(f.binding.candidate(completed).candidate_status, ok ? "COMPLETED" : "FAILED");
        await assert.rejects(f.binding.invoke("native", {}, execution("dependent")), /WORKER_CALL_NOT_ADMITTED/);
        assert.equal(f.host.dispatches, 1);
        await f.binding.close();
    }
});

test("cancelled observation and a rejected concurrent call retain the admitted native settlement", async () => {
    const f = fixture();
    f.host.blocked = Promise.withResolvers();
    await f.binding.initialize();
    const running = f.binding.invoke("native", {}, execution());
    await assert.rejects(f.binding.invoke("native", {}, execution("concurrent")), /WORKER_CALL_NOT_ADMITTED/);
    f.binding.cancel();
    let settled = false;
    const drained = f.binding.quiesce().then(() => { settled = true; });
    await new Promise(resolveWait => setTimeout(resolveWait, 20));
    assert.equal(settled, false);
    f.host.blocked.resolve(f.host.response({ call_id: "call-1" }));
    await running;
    await drained;
    await f.binding.close();
});

test("uncertain NOT_FOUND expires without another dispatch", async () => {
    const f = fixture({ timeout: 200 });
    f.host.uncertain = f.host.alwaysMissing = true;
    await f.binding.initialize();
    await assert.rejects(f.binding.invoke("native", {}, execution()), /WORKER_LEASE_EXPIRED/);
    assert.equal(f.host.dispatches, 1);
    await f.binding.close();
});

test("result digest mismatch closes the job", async () => {
    const f = fixture();
    f.host.badHash = true;
    await f.binding.initialize();
    await assert.rejects(f.binding.invoke("native", {}, execution()), /WORKER_RESULT_RECEIPT_MISMATCH/);
    assert.equal(f.binding.failureCode, "WORKER_RESULT_RECEIPT_MISMATCH");
    await f.binding.close();
});

test("installed MCP bridge finalizer restores the exact single host text after projection", async () => {
    const f = fixture();
    await f.binding.initialize();
    const definition = f.binding.definition({ get: () => undefined }, f.catalog.tools[0]);
    const exec = execution();
    const value = await definition.execute({}, exec);
    const result = definition.finalizeContent(exec, { isError: false, value, content: [{ type: "text", text: "truncated" }] });
    assert.deepEqual(result, [{ type: "text", text: JSON.stringify(f.host.outcome) }]);
    await f.binding.close();
});

test("prepared request validation rejects ambient context, private values and changed schemas", async () => {
    const f = fixture();
    await f.binding.initialize();
    const options = { provider: "zai-coding-plan", model: "glm-5.3-flash", reasoningEffort: "high", sessionId: "owned",
        messages: f.catalog.prepared_messages.map(message => ({ role: message.role.toLowerCase(), content: [{ type: "text", text: message.content }] })),
        tools: f.catalog.tools.map(tool => ({ name: tool.name, description: tool.description, parameters: tool.input_schema })) };
    f.binding.validateRequest(options, "owned");
    assert.throws(() => f.binding.validateRequest({ ...options, messages: [...options.messages,
        { role: "developer", content: [{ type: "text", text: "Ambient context" }] }] }, "owned"), /AMBIENT_CONTEXT_REJECTED/);
    assert.throws(() => f.binding.validateRequest({ ...options, messages: [{ role: "system", content: [{ type: "text", text: f.value.capability }] }, options.messages[1]] }, "owned"), /PRIVATE_VALUE_IN_MODEL_CONTEXT/);
    assert.throws(() => f.binding.validateRequest({ ...options, tools: [] }, "owned"), /MODEL_TOOL_CATALOG_CHANGED/);
    await f.binding.close();
});

test("finalization retries the exact candidate and a changed candidate is rejected", async () => {
    const f = fixture();
    f.host.finalUncertain = true;
    await f.binding.initialize();
    const candidate = f.binding.candidate(completed);
    await f.binding.finalize(candidate);
    assert.equal(f.binding.acknowledged, true);
    assert.deepEqual(f.host.finals[0], f.host.finals[1]);
    await assert.rejects(f.binding.finalize({ ...candidate, candidate_text: "Changed" }), /FINALIZATION_CONFLICT/);
    await f.binding.close();
});

test("mismatched and missing finalization ACK cannot claim completion", async () => {
    for (const missing of [false, true]) {
        const f = fixture({ timeout: 200 });
        f.host.badAck = !missing; f.host.neverAck = missing;
        await f.binding.initialize();
        await assert.rejects(f.binding.finalize(f.binding.candidate(completed)));
        assert.equal(f.binding.acknowledged, false);
        await f.binding.close();
    }
});

test("real MCP SDK legacy serialization and session disposal preserve one dispatch after a lost response", async () => {
    const f = fixture();
    const wire = [];
    let loseDispatch = true;
    const fakeFetch = async (url, options = {}) => {
        const method = options.method ?? "GET";
        const body = options.body ? JSON.parse(options.body) : undefined;
        const requestHeaders = new Headers(options.headers);
        assert.equal(requestHeaders.get("authorization") === `Bearer ${f.value.capability}`, true, "Facade capability header must be preserved");
        if (method === "DELETE" || ["tools/call", "notifications/initialized"].includes(body?.method)) {
            assert.equal(requestHeaders.get("mcp-session-id"), "synthetic-session");
        }
        wire.push({ method, body });
        const headers = { "content-type": "application/json", "mcp-session-id": "synthetic-session" };
        if (method === "GET") return new Response(null, { status: 405 });
        if (method === "DELETE") return new Response(null, { status: 200 });
        if (body.method === "notifications/initialized") return new Response(null, { status: 202 });
        let result;
        if (body.method === "initialize") {
            result = { protocolVersion: "2025-11-25", capabilities: { tools: {} }, serverInfo: { name: "synthetic-facade", version: "1" } };
        } else if (body.method === "tools/call") {
            let service;
            let error = false;
            try { service = await f.host.call(body.params.name, body.params.arguments); }
            catch (failure) { service = { code: failure.code }; error = true; }
            if (body.params.name === "worker_call" && body.params.arguments.action === "dispatch" && loseDispatch) {
                loseDispatch = false;
                throw new TypeError("Synthetic response lost after host claim");
            }
            result = { content: [{ type: "text", text: JSON.stringify(service) }], isError: error };
        } else throw new Error("Unexpected SDK method");
        return new Response(JSON.stringify({ jsonrpc: "2.0", id: body.id, result }), { status: 200, headers });
    };
    const transport = await facadeTransport(f.value, fakeFetch);
    const binding = new JobBinding(f.value, join(process.env.DSH_TEST_RUNTIME, "wire-bootstrap.json"), transport);
    try {
        await binding.initialize();
        const result = await binding.invoke("native", { escaped: "<>&=", integerKeys: { "10": 1, "2": 2 }, nulls: [null] }, execution());
        assert.equal(result.model_result_text, JSON.stringify(f.host.outcome));
        assert.equal(f.host.dispatches, 1);
        assert.equal(f.host.lookups, 1);
        await binding.finalize(binding.candidate(completed));
    } finally { await binding.close(); }
    assert.equal(wire.some(entry => entry.body?.method === "server/discover"), false);
    assert.equal(wire.filter(entry => entry.body?.method === "tools/call" && entry.body.params.name === "worker_call"
        && entry.body.params.arguments.action === "dispatch").length, 1);
    assert.equal(wire.at(-1).method, "DELETE");
});

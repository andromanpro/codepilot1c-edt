/* SPDX-License-Identifier: MIT */
import { createHash } from "node:crypto";
import { readFile, lstat } from "node:fs/promises";
import { isDeepStrictEqual } from "node:util";
import { isAbsolute } from "node:path";
import { BlockAssembler, AssistantStreamAccumulator, expandAssistantStream, joinAssistantStreamText,
    Client, StreamableHTTPClientTransport, createMcpToolDefinition, NativeToolExecutor } from "./sdk-imports.mjs";

const DIGEST = /^[a-f0-9]{64}$/;
const UUID = /^[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}$/;
const BOOTSTRAP_FIELDS = new Set(["schema_version", "protocol_version", "endpoint", "capability", "job_id", "lease_id",
    "attempt", "specification_sha256", "catalog_sha256", "deadline_epoch_ms", "max_steps", "timeout_ms", "controller"]);

export class WorkerFailure extends Error {
    constructor(code) {
        super(/^[A-Z][A-Z0-9_]{0,119}$/.test(code) ? code : "WORKER_PROTOCOL_FAILED");
        this.code = this.message;
    }
}
export class TransportUncertain extends WorkerFailure {
    constructor() { super("WORKER_RESPONSE_UNCERTAIN"); }
}
export function requireCondition(condition, code) {
    if (!condition) throw new WorkerFailure(code);
}
export function sha256(text) { return createHash("sha256").update(text, "utf8").digest("hex"); }

/** Match the host's legacy recursively sorted Gson hash, including HTML escaping and object null omission. */
export function gsonCanonical(value) {
    if (value === null) return "null";
    if (Array.isArray(value)) return `[${value.map(gsonCanonical).join(",")}]`;
    if (typeof value === "object") {
        return `{${Object.keys(value).sort().filter(key => value[key] !== null)
            .map(key => `${gsonCanonical(key)}:${gsonCanonical(value[key])}`).join(",")}}`;
    }
    requireCondition(["string", "number", "boolean"].includes(typeof value)
        && (typeof value !== "number" || Number.isFinite(value)), "INVALID_JSON_VALUE");
    return JSON.stringify(value).replace(/[<>&='\u2028\u2029]/g,
        character => `\\u${character.charCodeAt(0).toString(16).padStart(4, "0")}`);
}

function sameFields(value, fields) {
    return value !== null && typeof value === "object" && !Array.isArray(value)
        && Object.keys(value).length === fields.size && Object.keys(value).every(key => fields.has(key));
}
function integer(value) { return Number.isSafeInteger(value); }
function text(value) { return typeof value === "string"; }
function loopback(value) {
    const url = new URL(value);
    requireCondition(url.protocol === "http:" && ["127.0.0.1", "localhost", "[::1]"].includes(url.hostname)
        && Number(url.port || 80) > 0 && url.username === "" && url.password === "" && url.search === "" && url.hash === "", "INVALID_WORKER_ENDPOINT");
    return url;
}

export async function readBootstrap(path) {
    try {
        requireCondition(isAbsolute(path), "ABSOLUTE_BOOTSTRAP_REQUIRED");
        const before = await lstat(path, { bigint: true });
        requireCondition(before.isFile() && before.size > 0n && before.size <= 65536n, "INVALID_BOOTSTRAP_FILE");
        const content = await readFile(path, { encoding: "utf8" });
        const after = await lstat(path, { bigint: true });
        requireCondition(before.ino === after.ino && before.size === after.size && before.mtimeNs === after.mtimeNs,
            "BOOTSTRAP_CHANGED");
        return JSON.parse(content);
    } catch {
        throw new WorkerFailure("WORKER_BOOTSTRAP_FAILED");
    }
}

/** One facade lease. Private bootstrap and capability never become Agent metadata or prompt inputs. */
export class JobBinding {
    #bootstrap;
    #path;
    #transport;
    #agent;
    #catalog;
    #definitions;
    #receipts = new Map();
    #modelReceipts = new Map();
    #active = false;
    #closed = false;
    #nativeActive = new Set();
    #disposition = "CONTINUE";
    #failure;
    #cancelled = false;
    #deadline;
    #calls = 0;
    #requests = 0;
    #offeredSteps = 0;
    #stepLimit = false;
    #acknowledged = false;
    #finalCandidate;
    #event;
    #requestActive = new Set();
    #disposers = [];

    constructor(bootstrap, path, transport, event = () => {}) {
        requireCondition(sameFields(bootstrap, BOOTSTRAP_FIELDS) && bootstrap.schema_version === 1
            && bootstrap.protocol_version === 1, "INVALID_BOOTSTRAP");
        requireCondition(UUID.test(bootstrap.job_id) && UUID.test(bootstrap.lease_id) && DIGEST.test(bootstrap.capability)
            && DIGEST.test(bootstrap.specification_sha256) && DIGEST.test(bootstrap.catalog_sha256), "INVALID_BOOTSTRAP_IDENTITY");
        requireCondition(integer(bootstrap.attempt) && bootstrap.attempt >= 1 && integer(bootstrap.max_steps)
            && bootstrap.max_steps >= 1 && bootstrap.max_steps <= 100 && integer(bootstrap.timeout_ms)
            && bootstrap.timeout_ms >= 100 && bootstrap.timeout_ms <= 3600000 && integer(bootstrap.deadline_epoch_ms)
            && bootstrap.deadline_epoch_ms > Date.now(), "INVALID_BOOTSTRAP_BOUNDS");
        const endpoint = loopback(bootstrap.endpoint);
        requireCondition(endpoint.pathname === `/worker/${bootstrap.job_id}/${bootstrap.lease_id}/mcp`, "INVALID_WORKER_ENDPOINT");
        const controller = bootstrap.controller;
        requireCondition(controller?.kind === "dsh" && controller.model === "glm-5.3-flash"
            && controller.network_route === "direct" && controller.billing === "subscription"
            && ["low", "medium", "high", "max"].includes(controller.reasoning_effort), "INVALID_DSH_PROFILE");
        this.#bootstrap = bootstrap;
        this.#path = path;
        this.#transport = transport;
        this.#event = event;
        this.#deadline = performance.now() + Math.min(bootstrap.timeout_ms, bootstrap.deadline_epoch_ms - Date.now());
    }

    static async open(path, options = {}) {
        const bootstrap = await readBootstrap(path);
        const transport = options.transport ?? await facadeTransport(bootstrap);
        const binding = new JobBinding(bootstrap, path, transport, options.event);
        try { await binding.initialize(); return binding; }
        catch (failure) { await transport.close(); throw failure; }
    }
    get task() { return this.#catalog.prepared_messages[1].content; }
    get outputDirectory() { return this.#bootstrap.controller.output_directory; }
    get reasoningEffort() { return this.#bootstrap.controller.reasoning_effort; }
    get failureCode() { return this.#failure; }
    get disposition() { return this.#disposition; }
    get calls() { return this.#calls; }
    get acknowledged() { return this.#acknowledged; }
    get cancelled() { return this.#cancelled; }
    get remainingMilliseconds() { return Math.max(1, this.#deadline - performance.now()); }
    toJSON() { return { kind: "private-worker-binding" }; }

    safeText(value) {
        if (!text(value) || value.includes("\0")) return false;
        const normalized = value.toLowerCase().replace(/[\\/]+/g, "/");
        return !normalized.includes(this.#bootstrap.capability.toLowerCase())
            && !normalized.includes(this.#path.toLowerCase().replace(/[\\/]+/g, "/"));
    }
    safeDurableStream(stream) {
        const chunks = expandAssistantStream(stream).map(value => value.chunk);
        const reasoning = chunks.filter(chunk => chunk.type === "reasoning-delta").map(chunk => chunk.text).join("");
        const ended = chunks.filter(chunk => chunk.type === "block-end").map(chunk => chunk.block);
        const textBlocks = ended.filter(block => block.type === "text").map(block => block.text).join("");
        const reasoningBlocks = ended.filter(block => block.type === "reasoning").map(block => block.text).join("");
        const calls = new Map();
        for (const chunk of chunks.filter(chunk => chunk.type === "tool-call-delta")) {
            const key = JSON.stringify([chunk.index, chunk.id]);
            calls.set(key, (calls.get(key) ?? "") + chunk.argumentsDelta);
        }
        return this.safeText(joinAssistantStreamText(stream)) && this.safeText(reasoning)
            && this.safeText(textBlocks) && this.safeText(reasoningBlocks)
            && [...calls.values()].every(argumentsText => this.safeText(argumentsText));
    }
    #check() { requireCondition(performance.now() < this.#deadline, "WORKER_LEASE_EXPIRED"); }
    async #request(service, argumentsValue) {
        this.#check();
        let timeout;
        try {
            return await Promise.race([this.#transport.call(service, argumentsValue), new Promise((_, reject) => {
                timeout = setTimeout(() => reject(new TransportUncertain()), Math.min(2000, this.remainingMilliseconds));
            })]);
        } finally { clearTimeout(timeout); }
    }
    #fail(code) {
        this.#failure ??= /^[A-Z][A-Z0-9_]{0,119}$/.test(code) && this.safeText(code) ? code : "WORKER_PROTOCOL_FAILED";
        this.#closed = true;
        this.#agent?.cancel({ kind: "hook", reason: this.#failure }, { keepInbox: false });
    }
    cancel() {
        this.#cancelled = true;
        this.#closed = true;
        this.#agent?.cancel({ kind: "parent" }, { keepInbox: false });
    }
    fail(code) { this.#fail(code); }

    async initialize() {
        const identity = this.#bootstrap;
        const envelope = await this.#request("worker_catalog", { protocol_version: 1, job_id: identity.job_id,
            attempt: identity.attempt, specification_sha256: identity.specification_sha256 });
        requireCondition(text(envelope.catalog_json) && sha256(envelope.catalog_json) === identity.catalog_sha256
            && envelope.catalog_sha256 === identity.catalog_sha256 && this.safeText(envelope.catalog_json), "CATALOG_HASH_MISMATCH");
        const catalog = JSON.parse(envelope.catalog_json);
        for (const key of ["job_id", "lease_id", "attempt", "specification_sha256", "deadline_epoch_ms", "max_steps", "timeout_ms"]) {
            requireCondition(catalog[key] === identity[key], "CATALOG_IDENTITY_MISMATCH");
        }
        requireCondition(catalog.protocol_version === 1 && Array.isArray(catalog.prepared_messages)
            && catalog.prepared_messages.length === 2, "INVALID_PREPARED_MESSAGES");
        requireCondition(catalog.prepared_messages.every((message, index) => message.role === ["SYSTEM", "USER"][index]
            && text(message.content) && this.safeText(message.content)), "INVALID_PREPARED_MESSAGES");
        requireCondition(Array.isArray(catalog.tools) && catalog.tools.length >= 1 && catalog.tools.length <= 30,
            "INVALID_NATIVE_CATALOG");
        const names = new Set();
        for (const tool of catalog.tools) {
            requireCondition(text(tool.name) && /^[A-Za-z_][A-Za-z0-9_.-]{0,119}$/.test(tool.name)
                && !names.has(tool.name) && text(tool.description) && typeof tool.returns_control === "boolean"
                && tool.input_schema?.type === "object", "INVALID_NATIVE_TOOL");
            names.add(tool.name);
        }
        this.#catalog = catalog;
        this.#definitions = new Map(catalog.tools.map(tool => [tool.name, tool]));
    }

    installRequestBarrier(ctx, sessionId) {
        const binding = this;
        this.#disposers.push(ctx.on("llm/stream", function(options, next) {
            return (async function* () {
                binding.#check();
                binding.validateRequest(options, sessionId);
                if (binding.#requests >= binding.#bootstrap.max_steps) {
                    binding.#stepLimit = true;
                    binding.#fail("STEP_LIMIT");
                    throw new WorkerFailure("STEP_LIMIT");
                }
                requireCondition(!binding.#closed && binding.#requestActive.size === 0, "WORKER_REQUEST_NOT_ADMITTED");
                binding.#requests++;
                const stage = Promise.withResolvers();
                binding.#requestActive.add(stage.promise);
                const chunks = [];
                const assembler = new BlockAssembler();
                const durable = new AssistantStreamAccumulator();
                let bytes = 0;
                try {
                    for await (const chunk of next()) {
                        if (chunks.length === 0) binding.#event({ event: "model_stream_started", request_sequence: binding.#requests });
                        bytes += Buffer.byteLength(JSON.stringify(chunk), "utf8");
                        requireCondition(bytes <= 16 * 1024 * 1024, "MODEL_RESPONSE_TOO_LARGE");
                        const snapshot = durable.push({ time: Date.now(), chunk }).chunk;
                        assembler.push(snapshot);
                        chunks.push(snapshot);
                    }
                    const blocks = assembler.blocks();
                    const textChannel = blocks.filter(block => block.type === "text").map(block => block.text).join("");
                    const reasoningChannel = blocks.filter(block => block.type === "reasoning").map(block => block.text).join("");
                    const toolCalls = blocks.filter(block => block.type === "tool-call");
                    requireCondition(binding.safeText(textChannel) && binding.safeText(reasoningChannel)
                        && binding.safeDurableStream(durable.snapshot())
                        && toolCalls.every(block => binding.safeText(block.name) && binding.safeText(block.arguments))
                        && binding.safeText(JSON.stringify(blocks)) && binding.safeText(JSON.stringify(chunks)),
                    "PRIVATE_VALUE_IN_MODEL_RESPONSE");
                    if (!["error", "aborted"].includes(assembler.finish.kind)) {
                        const offered = Math.max(1, blocks.filter(block => block.type === "tool-call").length);
                        if (binding.#offeredSteps + offered > binding.#bootstrap.max_steps) {
                            binding.#stepLimit = true;
                            throw new WorkerFailure("STEP_LIMIT");
                        }
                        binding.#offeredSteps += offered;
                    }
                    requireCondition(!options.signal?.aborted, "WORKER_CANCELLED");
                    for (const chunk of chunks) yield chunk;
                } catch (failure) {
                    if (!binding.#cancelled) binding.#fail(failure instanceof WorkerFailure ? failure.code : "WORKER_MODEL_FAILED");
                    throw new WorkerFailure(binding.#failure ?? "WORKER_CANCELLED");
                } finally {
                    binding.#requestActive.delete(stage.promise);
                    stage.resolve();
                }
            })();
        }));
    }

    validateRequest(options, sessionId) {
        requireCondition(options.provider === "zai-coding-plan" && options.model === "glm-5.3-flash"
            && options.reasoningEffort === this.reasoningEffort && options.sessionId === sessionId
            && options.purpose === undefined && options.system === undefined, "WORKER_MODEL_ROUTE_MISMATCH");
        requireCondition(this.safeText(JSON.stringify(options.messages)), "PRIVATE_VALUE_IN_MODEL_CONTEXT");
        const messages = options.messages;
        requireCondition(Array.isArray(messages) && messages.length >= 2, "INVALID_MODEL_CONTEXT");
        for (let index = 0; index < 2; index++) {
            const message = messages[index];
            requireCondition(message.role === ["system", "user"][index] && message.content?.length === 1
                && message.content[0].type === "text" && message.content[0].text === this.#catalog.prepared_messages[index].content,
            "PREPARED_CONTEXT_CHANGED");
        }
        for (const message of messages.slice(2)) {
            requireCondition(["assistant", "tool"].includes(message.role), "AMBIENT_CONTEXT_REJECTED");
            if (message.role === "assistant") {
                requireCondition(message.source?.kind === "model" && message.source.provider === "zai-coding-plan"
                    && message.source.model === "glm-5.3-flash" && message.content.every(block => ["text", "reasoning", "tool-call"].includes(block.type)),
                "AMBIENT_CONTEXT_REJECTED");
            } else {
                const receipt = this.#modelReceipts.get(String(message.toolCallId));
                requireCondition(receipt && message.content?.length === 1 && message.content[0].type === "text"
                    && message.content[0].text === receipt.model_result_text
                    && sha256(message.content[0].text) === receipt.result_sha256, "MODEL_TOOL_TEXT_CHANGED");
            }
        }
        const expected = this.#catalog.tools.map(tool => ({ name: tool.name, description: tool.description, parameters: tool.input_schema }));
        requireCondition(isDeepStrictEqual(options.tools, expected), "MODEL_TOOL_CATALOG_CHANGED");
        this.#event({ event: "model_request_admitted", request_sequence: this.#requests + 1,
            context_sha256: sha256(JSON.stringify(messages)), catalog_sha256: this.#bootstrap.catalog_sha256 });
    }

    setup(agentCtx, agent) {
        this.#agent = agent;
        if (this.#cancelled) agent.cancel({ kind: "parent" }, { keepInbox: false });
        if (NativeToolExecutor) agentCtx.tools.setExecutor(new NativeToolExecutor(agentCtx, () => 1));
        else agentCtx.tools.presentAs("native");
        const inherited = agentCtx.tools.schemas(agent).map(tool => tool.name).filter(name => name !== "run_code");
        if (inherited.length > 0) agentCtx.tools.restrict({ deny: inherited });
        const definitions = this.#catalog.tools.map(tool => this.definition(agentCtx, tool));
        for (const definition of definitions) agentCtx.tools.register(definition);
        agentCtx.tools.guard(execution => {
            if (execution.agent !== agent || this.#closed || !this.#definitions.has(execution.name)) return "WORKER_ADMISSION_CLOSED";
            if (!this.safeText(JSON.stringify(execution.arguments))) {
                this.#fail("PRIVATE_VALUE_IN_TOOL_ARGUMENTS");
                return "WORKER_CALL_NOT_ADMITTED";
            }
            return undefined;
        });
        agentCtx.systemPrompt.section({ name: "worker-host-prepared", order: 0,
            text: this.#catalog.prepared_messages[0].content, interpolate: false, complete: true });
        agentCtx.systemPrompt.suppressRuntimeContext();
        return { commit: () => {
            const schemas = agentCtx.tools.schemas(agent);
            const expected = this.#catalog.tools.map(tool => ({ name: tool.name, description: tool.description, parameters: tool.input_schema }));
            requireCondition(isDeepStrictEqual(schemas, expected), "WORKER_VISIBLE_TOOLS_MISMATCH");
        } };
    }

    definition(ctx, tool) {
        const definition = createMcpToolDefinition(ctx, { name: tool.name, rawName: tool.name, description: tool.description,
            inputSchema: tool.input_schema, call: async (argumentsValue, execution) => {
                const receipt = await this.invoke(tool.name, argumentsValue, execution);
                if (receipt.disposition !== "CONTINUE") {
                    requireCondition(typeof execution.concludeTurn === "function", "CONTROL_API_UNAVAILABLE");
                    execution.concludeTurn();
                }
                return { content: [{ type: "text", text: receipt.model_result_text }], isError: false };
            } });
        definition.finalizeContent = (execution, result) => {
            const receipt = this.#receipts.get(execution.token);
            if (!receipt || result.isError) return undefined;
            const content = result.value?.content;
            if (!Array.isArray(content) || content.length !== 1 || content[0].type !== "text" || content[0].text !== receipt.model_result_text) {
                this.#fail("WORKER_RESULT_VALUE_CHANGED");
                return undefined;
            }
            return [{ type: "text", text: receipt.model_result_text }];
        };
        definition.isConcurrencySafe = () => false;
        return definition;
    }

    invoke(name, argumentsValue, execution) {
        const operation = this.#invoke(name, argumentsValue, execution);
        const settled = operation.then(() => {}, () => {});
        this.#nativeActive.add(settled);
        settled.then(() => this.#nativeActive.delete(settled));
        return operation;
    }
    async #invoke(name, argumentsValue, execution) {
        let admitted = false;
        try {
            requireCondition(!this.#closed && !this.#active && this.#definitions.has(name)
                && this.#calls < this.#bootstrap.max_steps && this.safeText(JSON.stringify(argumentsValue)), "WORKER_CALL_NOT_ADMITTED");
            this.#active = true;
            admitted = true;
            const sequence = ++this.#calls;
            const dispatch = { protocol_version: 1, action: "dispatch", catalog_sha256: this.#bootstrap.catalog_sha256,
                call_id: `call-${sequence}`, call_sequence: sequence, tool: name, arguments: argumentsValue };
            const claim = { ...dispatch }; delete claim.protocol_version; delete claim.action;
            const expected = sha256(gsonCanonical(claim));
            let request = dispatch;
            let response;
            while (true) {
                this.#check();
                try { response = await this.#request("worker_call", request); }
                catch (failure) {
                    if (failure instanceof TransportUncertain || request !== dispatch && failure.code === "WORKER_CALL_NOT_FOUND") {
                        request = { protocol_version: 1, action: "result", call_id: dispatch.call_id };
                        await new Promise(resolveWait => setTimeout(resolveWait, 20));
                        continue;
                    }
                    throw failure;
                }
                requireCondition(response.protocol_version === 1 && response.call_id === dispatch.call_id
                    && response.request_sha256 === expected && ["CLAIMED", "RUNNING", "SETTLED"].includes(response.state), "WORKER_CALL_RECEIPT_MISMATCH");
                if (response.state === "SETTLED") break;
                request = { protocol_version: 1, action: "result", call_id: dispatch.call_id };
                await new Promise(resolveWait => setTimeout(resolveWait, 20));
            }
            const result = response.tool_result;
            requireCondition(sameFields(result, new Set(["ok", "code", "message", "data"])) && typeof result.ok === "boolean"
                && text(result.code) && result.code.trim().length > 0 && text(result.message) && result.message.trim().length > 0
                && text(response.model_result_text)
                && this.safeText(response.model_result_text) && sha256(response.model_result_text) === response.result_sha256
                && isDeepStrictEqual(JSON.parse(response.model_result_text), result), "WORKER_RESULT_RECEIPT_MISMATCH");
            const control = this.#definitions.get(name).returns_control || result.code === "RETURN_CONTROL";
            const expectedDisposition = control ? result.ok ? "RETURN_CONTROL" : "STOP_ERROR" : "CONTINUE";
            requireCondition(response.disposition === expectedDisposition, "INVALID_WORKER_DISPOSITION");
            this.#disposition = response.disposition;
            this.#closed ||= control;
            this.#receipts.set(execution.token, response);
            this.#modelReceipts.set(String(execution.callId), response);
            this.#event({ event: "native_call_settled", call_id: dispatch.call_id, request_sha256: expected,
                result_sha256: response.result_sha256, disposition: response.disposition });
            return response;
        } catch (failure) {
            this.#fail(failure instanceof WorkerFailure ? failure.code : "WORKER_PROTOCOL_FAILED");
            throw new WorkerFailure(this.#failure);
        } finally { if (admitted) this.#active = false; }
    }

    async quiesce() {
        await Promise.all([...this.#nativeActive]);
        await Promise.all([...this.#requestActive]);
    }
    candidate(outcome) {
        const completed = outcome.reason?.kind === "completed" && !this.#failure && !this.#cancelled && this.#disposition !== "STOP_ERROR";
        const controlReceipt = [...this.#receipts.values()].findLast(receipt => receipt.disposition !== "CONTINUE");
        let candidateText = controlReceipt?.tool_result.message ?? outcome.text ?? "WORKER_FAILED";
        if (!this.safeText(candidateText)) { this.#fail("UNSAFE_CANDIDATE_REJECTED"); candidateText = "WORKER_FAILED"; }
        return { protocol_version: 1, catalog_sha256: this.#bootstrap.catalog_sha256, finalization_id: "final-1",
            candidate_status: completed && !this.#failure ? "COMPLETED" : "FAILED", candidate_text: candidateText,
            execution_receipt: { termination_reason: this.#cancelled ? "cancelled" : this.#stepLimit ? "step_limit" : this.#disposition === "STOP_ERROR" ? "failed"
                    : controlReceipt ? "returned_control" : outcome.reason?.kind ?? "failed",
                model_steps: this.#offeredSteps, model_steps_scope: "offered_dynamic_calls_plus_final_answer",
                model_requests: this.#requests, model: "glm-5.3-flash", provider: "zai-coding-plan", reasoning_effort: this.reasoningEffort,
                network_route: "direct", billing: "subscription", provenance: "controller",
                state_verification_required: (!completed || Boolean(this.#failure)) && this.#calls > 0,
                profile_manifest_sha256: this.#bootstrap.controller.profile_manifest_sha256, profile_manifest_authority: "host" },
            accounting_receipt: { provenance: "dsh_session", usage_status: "unavailable", cost_status: "unavailable", http_request_count_status: "unavailable" } };
    }
    async finalize(candidate) {
        this.#closed = true;
        requireCondition(this.safeText(JSON.stringify(candidate)) && (!this.#finalCandidate || isDeepStrictEqual(this.#finalCandidate, candidate)), "FINALIZATION_CONFLICT");
        this.#finalCandidate = structuredClone(candidate);
        while (true) {
            this.#check();
            try {
                const ack = await this.#request("worker_finalize", structuredClone(this.#finalCandidate));
                requireCondition(ack.protocol_version === 1 && ack.state === "ACKNOWLEDGED" && ack.finalization_id === candidate.finalization_id, "FINALIZE_ACK_MISMATCH");
                this.#acknowledged = true;
                return;
            } catch (failure) {
                if (!(failure instanceof TransportUncertain)) throw failure;
                await new Promise(resolveWait => setTimeout(resolveWait, 20));
            }
        }
    }
    async close() {
        this.#closed = true;
        await this.quiesce();
        for (const dispose of this.#disposers.reverse()) dispose();
        this.#disposers.length = 0;
        await this.#transport.close();
    }
}

export async function facadeTransport(bootstrap, fetcher = globalThis.fetch) {
    const endpoint = loopback(bootstrap.endpoint);
    const client = new Client({ name: "codepilot-dsh-worker", version: "1" }, { capabilities: {}, versionNegotiation: { mode: "legacy" } });
    const transport = new StreamableHTTPClientTransport(endpoint, { requestInit: { headers: { Authorization: `Bearer ${bootstrap.capability}` } },
        fetch: (url, options = {}) => {
            loopback(String(url));
            const closeSignal = options.method === "DELETE" ? AbortSignal.timeout(2000) : undefined;
            const signal = closeSignal ? options.signal ? AbortSignal.any([options.signal, closeSignal]) : closeSignal : options.signal;
            return fetcher(url, { ...options, signal, redirect: "error" });
        } });
    try { await client.connect(transport, { timeout: 2000 }); }
    catch {
        await client.close();
        throw new WorkerFailure("FACADE_CONNECT_FAILED");
    }
    return {
        async call(service, argumentsValue) {
            let result;
            try {
                // The generic spec request avoids callTool's optional header-mismatch replay path.
                result = await client.request({ method: "tools/call", params: { name: service, arguments: argumentsValue } }, { timeout: 2000 });
            } catch { throw new TransportUncertain(); }
            requireCondition(result.content?.length === 1 && result.content[0].type === "text", "INVALID_SERVICE_ENVELOPE");
            const value = JSON.parse(result.content[0].text);
            if (result.isError) throw new WorkerFailure(value.code);
            return value;
        },
        async close() {
            try { await transport.terminateSession(); }
            finally { await client.close(); }
        }
    };
}

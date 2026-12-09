/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.core.agent.worker;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

import com.codepilot1c.core.tools.ITool;
import com.codepilot1c.core.tools.ToolResult;
import com.google.gson.Gson;
import com.google.gson.JsonObject;

/** Local control tool, registered only for the bounded worker that owns the question. */
final class ArchitectQuestionTool implements ITool {
    private final Consumer<JsonObject> receive;

    ArchitectQuestionTool(Consumer<JsonObject> receive) {
        this.receive = receive;
    }

    @Override public String getName() { return "ask_architect"; }
    @Override public String getDescription() {
        return "Return a question to the architect when essential information is missing, sources conflict,"
                + " or execution would violate the approved architecture. Include concrete evidence and impact."
                + " Every text field must be nonblank and at most 16000 UTF-16 code units (Java String.length)."
                + " JSON Schema maxLength counts Unicode code points, so the handler additionally checks the UTF-16 bound."
                + " This ends the current attempt before any following tool call. Await the architect's reply.";
    }
    @Override public String getParameterSchema() {
        return """
                {"type":"object","additionalProperties":false,"properties":{
                  "reason":{"type":"string","enum":["missing_information","contradictory_sources","architecture_conflict"]},
                  "question":{"type":"string","minLength":1,"maxLength":16000},"evidence":{"type":"string","minLength":1,"maxLength":16000},
                  "impact":{"type":"string","minLength":1,"maxLength":16000},"options":{"type":"string","minLength":1,"maxLength":16000},"partial_work":{"type":"string","minLength":1,"maxLength":16000,"description":"Nonblank work summary. If no changes were made, say so explicitly."}
                },"required":["reason","question","evidence","impact","options","partial_work"]}
                """;
    }
    @Override public CompletableFuture<ToolResult> execute(Map<String, Object> parameters) {
        JsonObject question = new Gson().toJsonTree(parameters).getAsJsonObject();
        try {
            if (!parameters.keySet().equals(Set.of("reason", "question", "evidence", "impact", "options", "partial_work"))) {
                throw new IllegalArgumentException("Unexpected architect question field");
            }
            validate(question);
        } catch (IllegalArgumentException invalid) {
            return CompletableFuture.completedFuture(ToolResult.handoffFailure("WORKER_QUESTION_INVALID"));
        }
        question.addProperty("question_id", UUID.randomUUID().toString());
        receive.accept(question);
        return CompletableFuture.completedFuture(ToolResult.success("Architect clarification required.",
                ToolResult.ToolResultType.HANDOFF, question.deepCopy()));
    }

    static void validate(JsonObject question) {
        for (String field : Set.of("reason", "question", "evidence", "impact", "options", "partial_work")) {
            if (!question.has(field) || !question.get(field).isJsonPrimitive()
                    || !question.getAsJsonPrimitive(field).isString()
                    || question.get(field).getAsString().isBlank()
                    || question.get(field).getAsString().length() > 16_000) {
                throw new IllegalArgumentException("Invalid architect question");
            }
        }
        if (!Set.of("missing_information", "contradictory_sources", "architecture_conflict")
                .contains(question.get("reason").getAsString())) {
            throw new IllegalArgumentException("Invalid architect question reason");
        }
    }
}

/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.ui.views;

import java.util.function.Consumer;

import com.codepilot1c.core.model.LlmResponse;
import com.codepilot1c.core.model.LlmStreamChunk;

/** Delivers terminal accounting before the handler may start a new round-trip. */
final class ChatStreamCompletion implements Consumer<LlmStreamChunk> {

    private final Consumer<LlmStreamChunk> downstream;
    private LlmStreamChunk usage;
    private LlmStreamChunk tools;
    private LlmStreamChunk terminal;
    private boolean failed;

    ChatStreamCompletion(Consumer<LlmStreamChunk> downstream) {
        this.downstream = downstream;
    }

    @Override
    public void accept(LlmStreamChunk chunk) {
        if (failed) return;
        if (chunk.isError()) {
            failed = true;
            downstream.accept(chunk);
        } else if (chunk.hasUsage()) {
            usage = chunk;
        } else if (chunk.hasToolCalls()) {
            if (tools == null) tools = chunk;
        } else if (chunk.isComplete()) {
            terminal = chunk;
        } else {
            downstream.accept(chunk);
        }
    }

    void finish() {
        if (failed) return;
        if (usage != null) downstream.accept(usage);
        if (tools != null) downstream.accept(tools);
        if (terminal == null) {
            String reason = tools == null ? LlmResponse.FINISH_REASON_STOP : LlmResponse.FINISH_REASON_TOOL_USE;
            terminal = LlmStreamChunk.complete(reason);
        }
        downstream.accept(terminal);
    }
}

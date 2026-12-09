/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.ui.views;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

import com.codepilot1c.core.model.LlmResponse;
import com.codepilot1c.core.model.LlmStreamChunk;
import com.codepilot1c.core.model.ToolCall;

public class ChatStreamCompletionTest {

    @Test
    public void forwardsContentImmediatelyAndRegistersTrailingUsageBeforeTools() {
        var received = new ArrayList<LlmStreamChunk>();
        var completion = new ChatStreamCompletion(received::add);
        var text = LlmStreamChunk.content("initial text");
        var tools = LlmStreamChunk.toolCalls(List.of(new ToolCall("id", "read_file", "{}")));
        var end = LlmStreamChunk.complete(LlmResponse.FINISH_REASON_TOOL_USE);
        var stats = LlmStreamChunk.usage(new LlmResponse.Usage(6054, 5760, 80, 6134));

        completion.accept(text);
        completion.accept(tools);
        completion.accept(end);
        completion.accept(stats);
        assertEquals(List.of(text), received);
        completion.finish();
        assertEquals(List.of(text, stats, tools, end), received);
        assertEquals(5760, received.get(1).getUsage().getCacheReadInputTokens());
    }

    @Test
    public void registersExplicitZeroBeforeClosingATextReply() {
        var received = new ArrayList<LlmStreamChunk>();
        var completion = new ChatStreamCompletion(received::add);
        var end = LlmStreamChunk.complete("stop");
        var zero = LlmStreamChunk.usage(new LlmResponse.Usage(100, 0, 10, 110));
        completion.accept(end);
        completion.accept(zero);
        completion.finish();
        assertEquals(List.of(zero, end), received);
        assertTrue(received.get(0).getUsage().hasCacheReadCount());
    }

    @Test
    public void anErrorAfterToolArgumentsDoesNotDispatchTheTool() {
        var received = new ArrayList<LlmStreamChunk>();
        var completion = new ChatStreamCompletion(received::add);
        completion.accept(LlmStreamChunk.toolCalls(List.of(new ToolCall("id", "read_file", "{}"))));
        var error = LlmStreamChunk.error("connection failed");
        completion.accept(error);
        completion.finish();
        assertEquals(1, received.size());
        assertSame(error, received.get(0));
    }
}

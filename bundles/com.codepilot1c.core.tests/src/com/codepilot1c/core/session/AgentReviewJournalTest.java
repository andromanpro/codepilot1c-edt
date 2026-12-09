// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.session;

import static org.junit.Assert.*;

import java.util.List;
import java.util.Map;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.codepilot1c.core.agent.prompts.InstructionContextService.InstructionLayer;
import com.codepilot1c.core.agent.prompts.InstructionContextService.LayerKind;
import com.codepilot1c.core.agent.prompts.SystemPromptAssembler.PromptAssembly;
import com.codepilot1c.core.model.LlmMessage;
import com.codepilot1c.core.model.LlmRequest;
import com.codepilot1c.core.tools.ToolResult;
import com.google.gson.Gson;

public class AgentReviewJournalTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void historySeparatesTurnsOwnersAndPhysicalProjects() throws Exception {
        var root = folder.getRoot().toPath();
        var history = new AgentReviewJournal(root);
        var first = change("file:/first", "first", "agent update");
        var another = change("file:/second", "second", "other project");
        var firstEntry = new AgentReviewJournal.Entry("turn1", "edit_file", first);
        var secondEntry = new AgentReviewJournal.Entry("turn2", "write_file", another);
        history.append("chat-a", firstEntry);
        history.append("chat-a", secondEntry);
        history.append("worker-b", new AgentReviewJournal.Entry("job2", "edit_file", another));

        var reopened = new AgentReviewJournal(root);
        assertEquals(List.of(firstEntry), reopened.readProject("chat-a", "file:/first"));
        assertEquals(List.of(secondEntry), reopened.readProject("chat-a", "file:/second"));
        assertEquals(List.of(), reopened.readProject("worker-b", "file:/first"));
        assertEquals("job2", reopened.read("worker-b").get(0).task());
        assertThrows(IllegalArgumentException.class, () -> reopened.read("chat-../invalid"));
    }

    @Test
    public void hostEvidenceDoesNotChangePromptOrToolSerialization() {
        var change = change("file:/fixture", "local secret", "verified replacement");
        var success = ToolResult.success("Changed").withSourceChange(change);
        assertEquals(change, success.getSourceChange());
        assertEquals("Changed", success.getContentForLlm(1024));
        assertFalse(new Gson().toJson(success).contains("local secret"));
        assertNull(ToolResult.failure("Rejected").withSourceChange(change).getSourceChange());
        assertNull(change("file:/fixture", "unchanged", "unchanged"));
    }

    @Test
    public void firstRequestSummaryReopensWithoutStoringThePromptOrAnotherTurnsChanges() throws Exception {
        var root = folder.getRoot().toPath();
        var history = new AgentReviewJournal(root);
        String prompt = "instructions body is never written to the summary";
        String userText = "the user's actual message is never written to the summary";
        var request = LlmRequest.builder().systemMessage(prompt).addMessage(LlmMessage.user(userText)).build();
        var layer = new InstructionLayer(LayerKind.values()[0], "F:/private/project/AGENTS.md", prompt,
                "found", null, prompt.length(), prompt.length());
        var assembly = new PromptAssembly(prompt, List.of(layer), List.of(), List.of(), false);
        var summary = AgentReviewJournal.RequestContext.capture("turn1", "F:/private/project", "build", "Fixture",
                request, assembly);
        history.appendRequest("chat-a", summary);
        history.appendRequest("chat-a", AgentReviewJournal.RequestContext.capture("turn1", "Other", "read", "Fixture",
                request, assembly));
        history.append("chat-a", new AgentReviewJournal.Entry("turn2", "edit_file", change("file:/project", "A", "B")));

        var reopened = new AgentReviewJournal(root);
        assertEquals(List.of(summary), reopened.readRequests("chat-a"));
        assertEquals(List.of(), reopened.readRequests("chat-b"));
        assertEquals("turn2", reopened.read("chat-a").get(0).task());
        assertEquals(Map.of("system", 1, "user", 1), summary.messages());
        assertEquals(prompt.length(), summary.systemCharacters());
        assertEquals("project", summary.project());
        assertTrue(summary.instructions().get(0).contains("AGENTS.md"));
        String stored = java.nio.file.Files.readString(root.resolve("chat-a.requests.json"));
        assertFalse(stored.contains(prompt));
        assertFalse(stored.contains(userText));
        assertFalse(stored.contains("F:/private"));
    }

    @Test
    public void excerptContainsALateEdit() {
        var text = "same line\n".repeat(1500);
        var change = change("file:/fixture", text + "before", text + "after");
        assertTrue(change.excerpt());
        assertTrue(change.before().endsWith("before"));
        assertTrue(change.after().endsWith("after"));
        assertTrue(change.before().length() < text.length());
    }

    private static AgentSourceChange change(String location, String before, String after) {
        return AgentSourceChange.of("Fixture", location, "src/Module.bsl", before, after);
    }
}

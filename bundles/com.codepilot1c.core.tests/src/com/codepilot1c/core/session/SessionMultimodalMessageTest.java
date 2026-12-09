package com.codepilot1c.core.session;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;
import static org.junit.Assert.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.Rule;
import org.junit.rules.TemporaryFolder;

import org.junit.Test;

import com.codepilot1c.core.model.LlmAttachment;
import com.codepilot1c.core.model.LlmContentPart;
import com.codepilot1c.core.model.LlmMessage;
import com.codepilot1c.core.session.ISessionStore.SessionStoreException;

public class SessionMultimodalMessageTest {

    @Rule
    public final TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void failedSaveLeavesPreviousChatReadable() throws Exception {
        Path directory = folder.getRoot().toPath();
        var store = new FileSessionStore(directory);
        String id = "existing-chat";
        var previous = new Session(id);
        previous.addMessage(SessionMessage.user("previous conversation"));
        store.save(previous);
        Path file = directory.resolve(id + ".json");
        byte[] previousBytes = Files.readAllBytes(file);

        var failedUpdate = new Session(id) {
            @Override
            public List<SessionMessage> getMessages() {
                throw new IllegalStateException("Cannot read message snapshot");
            }
        };
        Exception error;
        try {
            store.save(failedUpdate);
            fail("Expected a save failure");
            return;
        } catch (SessionStoreException | IllegalStateException caught) {
            error = caught;
        }

        assertArrayEquals(previousBytes, Files.readAllBytes(file));
        assertEquals("previous conversation", store.load(id).orElseThrow().getMessages().get(0).getContent());
        assertTrue(error instanceof SessionStoreException);
        try (var files = Files.list(directory)) {
            assertEquals(List.of(file), files.toList());
        }

        previous.addMessage(SessionMessage.assistant("next answer"));
        store.save(previous);
        assertEquals(2, store.load(id).orElseThrow().getMessages().size());
    }

    @Test
    public void toLlmMessagesPreservesUserContentParts() {
        Session session = new Session("multimodal-session"); //$NON-NLS-1$
        LlmAttachment attachment = LlmAttachment.builder()
                .kind(LlmAttachment.Kind.FILE)
                .displayName("requirements.md") //$NON-NLS-1$
                .mimeType("text/markdown") //$NON-NLS-1$
                .originalPath("/tmp/requirements.md") //$NON-NLS-1$
                .previewText("# Requirements") //$NON-NLS-1$
                .sizeBytes(128)
                .build();
        List<LlmContentPart> parts = List.of(
                LlmContentPart.text("Посмотри документ"), //$NON-NLS-1$
                LlmContentPart.file(attachment));
        LlmMessage message = LlmMessage.user(parts);

        session.addMessage(SessionMessage.user(message.getContent(), parts));

        List<LlmMessage> llmMessages = session.toLlmMessages();
        assertEquals(1, llmMessages.size());

        LlmMessage restored = llmMessages.get(0);
        assertTrue(restored.hasContentParts());
        assertEquals(2, restored.getContentParts().size());
        assertEquals(1, restored.getAttachments().size());
        assertTrue(restored.getTextualContentFallback().contains("# Requirements")); //$NON-NLS-1$
        assertEquals("requirements.md", restored.getAttachments().get(0).getDisplayName()); //$NON-NLS-1$
    }

    @Test
    public void toLlmMessagesPreservesAssistantReasoningContent() {
        Session session = new Session("reasoning-session"); //$NON-NLS-1$
        session.addMessage(SessionMessage.assistant("visible answer", "private reasoning")); //$NON-NLS-1$ //$NON-NLS-2$

        List<LlmMessage> llmMessages = session.toLlmMessages();

        assertEquals(1, llmMessages.size());
        assertEquals("visible answer", llmMessages.get(0).getContent()); //$NON-NLS-1$
        assertEquals("private reasoning", llmMessages.get(0).getReasoningContent()); //$NON-NLS-1$
    }
}

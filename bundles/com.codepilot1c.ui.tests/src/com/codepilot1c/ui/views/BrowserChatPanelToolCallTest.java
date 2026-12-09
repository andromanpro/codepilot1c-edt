/*
 * Copyright (c) 2024 Example
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, version 3.
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package com.codepilot1c.ui.views;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.function.BooleanSupplier;

import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.codepilot1c.ui.views.BrowserChatPanel.ToolCallDisplayData;
import com.codepilot1c.ui.views.BrowserChatPanel.ToolCallStatus;

public class BrowserChatPanelToolCallTest {

    private static final long WAIT_TIMEOUT_MS = 10_000L;
    private static final String DIAGRAM = "flowchart LR\n A[Начало] --> B[Конец]"; //$NON-NLS-1$

    private Display display;
    private Shell shell;
    private BrowserChatPanel panel;

    @Before
    public void setUp() {
        display = Display.getCurrent();
        if (display == null) {
            display = Display.getDefault();
        }
        shell = new Shell(display);
        shell.setSize(900, 700);
        panel = new BrowserChatPanel(shell);
        shell.open();
        waitUntil(() -> panel.isBrowserAvailable(), "BrowserChatPanel did not become ready"); //$NON-NLS-1$
    }

    @After
    public void tearDown() {
        if (shell != null && !shell.isDisposed()) {
            shell.dispose();
        }
        drainEvents();
    }

    @Test
    public void addToolCallCardsRendersVisibleCards() {
        panel.addMessage("AI", "", true); //$NON-NLS-1$ //$NON-NLS-2$

        panel.addToolCallCards(List.of(
                new ToolCallDisplayData("call_1", "glob", "{\"pattern\":\"**/Configuration.mdo\"}"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                new ToolCallDisplayData("call_2", "read_file", //$NON-NLS-1$ //$NON-NLS-2$
                        "{\"path\":\"Configuration.mdo\",\"end_line\":20}") //$NON-NLS-1$
        ));

        waitUntil(() -> number("return document.querySelectorAll('.tool-call').length;") == 2, //$NON-NLS-1$
                "tool-call cards were not rendered"); //$NON-NLS-1$

        assertEquals(2, number("return document.querySelectorAll('.tool-call').length;")); //$NON-NLS-1$
        assertTrue(booleanValue(
                "return document.querySelector('.tool-calls-group').classList.contains('expanded');")); //$NON-NLS-1$
        assertEquals(2, number("return document.querySelectorAll('.message.assistant .tool-call').length;")); //$NON-NLS-1$
    }

    @Test
    public void updateToolCallResultShowsSuccessPreview() {
        panel.addToolCallCards(List.of(
                new ToolCallDisplayData("call_1", "glob", "{\"pattern\":\"**/Configuration.mdo\"}"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                new ToolCallDisplayData("call_2", "read_file", //$NON-NLS-1$ //$NON-NLS-2$
                        "{\"path\":\"Configuration.mdo\",\"end_line\":20}") //$NON-NLS-1$
        ));
        waitUntil(() -> number("return document.querySelectorAll('.tool-call').length;") == 2, //$NON-NLS-1$
                "tool-call cards were not rendered"); //$NON-NLS-1$

        panel.updateToolCallResult("call_2", ToolCallStatus.SUCCESS, "Готово · 2 символа", "line 1\nline 2"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        waitUntil(() -> booleanValue("return document.querySelector('[data-tool-call-id=\"call_2\"] " //$NON-NLS-1$
                        + ".tool-call-status').classList.contains('success');"), //$NON-NLS-1$
                "success status was not applied"); //$NON-NLS-1$

        assertTrue(booleanValue("return document.querySelector('[data-tool-call-id=\"call_2\"] " //$NON-NLS-1$
                + ".tool-call-status').classList.contains('success');")); //$NON-NLS-1$
        assertNotEquals("none", string("return document.querySelector('[data-tool-call-id=\"call_2\"] " //$NON-NLS-1$ //$NON-NLS-2$
                + ".tool-call-result').style.display;")); //$NON-NLS-1$
        assertTrue(booleanValue("return document.querySelector('[data-tool-call-id=\"call_2\"] " //$NON-NLS-1$
                + ".tool-call-result-preview').textContent.indexOf('line 2') >= 0;")); //$NON-NLS-1$
    }

    @Test
    public void typingIndicatorStaysInMessageFlowAfterToolCallCard() {
        panel.addMessage("AI", "", true); //$NON-NLS-1$ //$NON-NLS-2$
        panel.addToolCallCards(List.of(
                new ToolCallDisplayData("call_1", "delegate_to_agent", //$NON-NLS-1$ //$NON-NLS-2$
                        "{\"agentType\":\"dcs\"}") //$NON-NLS-1$
        ));
        panel.showTypingIndicator(true, "Ожидание ответа модели..."); //$NON-NLS-1$

        waitUntil(() -> booleanValue("var card = document.querySelector('.tool-call');" //$NON-NLS-1$
                + "var indicator = document.getElementById('typing-indicator');" //$NON-NLS-1$
                + "return !!card && !!indicator && indicator.parentElement.id === 'messages'" //$NON-NLS-1$
                + " && (card.compareDocumentPosition(indicator) & Node.DOCUMENT_POSITION_FOLLOWING) !== 0;"), //$NON-NLS-1$
                "typing indicator must follow the tool call in the scrollable message flow"); //$NON-NLS-1$
    }

    @Test
    public void newMessagesAreInsertedBeforePersistentTypingIndicator() {
        panel.showTypingIndicator(true, "Ожидание ответа модели..."); //$NON-NLS-1$
        panel.addMessage("Вы", "test prompt", false); //$NON-NLS-1$ //$NON-NLS-2$
        panel.addMessage("AI", "", true); //$NON-NLS-1$ //$NON-NLS-2$

        waitUntil(() -> number("return document.querySelectorAll('#messages .message').length;") == 2, //$NON-NLS-1$
                "messages were not rendered"); //$NON-NLS-1$
        assertTrue(booleanValue(
                "var msgs = document.querySelectorAll('#messages .message');" //$NON-NLS-1$
              + "return (msgs[msgs.length - 1].compareDocumentPosition(document.getElementById('typing-indicator')) " //$NON-NLS-1$
              + "& Node.DOCUMENT_POSITION_FOLLOWING) !== 0;")); //$NON-NLS-1$
    }

    @Test
    public void toolExecutionStageDoesNotShowDuplicateTypingIndicator() {
        panel.showTypingIndicator(true, "Ожидание ответа модели..."); //$NON-NLS-1$
        waitUntil(() -> "flex".equals(string("return document.getElementById('typing-indicator').style.display;")), //$NON-NLS-1$ //$NON-NLS-2$
                "typing indicator should be visible while waiting for the model"); //$NON-NLS-1$

        panel.setProcessingStage("Выполнение: delegate_to_agent"); //$NON-NLS-1$

        waitUntil(() -> "none".equals(string("return document.getElementById('typing-indicator').style.display;")), //$NON-NLS-1$ //$NON-NLS-2$
                "tool execution stage should be represented by the tool card, not a duplicate typing indicator"); //$NON-NLS-1$
    }

    @Test
    public void streamingReasoningUpdatePreservesExistingToolCards() {
        panel.addMessage("AI", "Начало", true); //$NON-NLS-1$ //$NON-NLS-2$
        panel.addToolCallCards(List.of(
                new ToolCallDisplayData("call_stream", "read_file", //$NON-NLS-1$ //$NON-NLS-2$
                        "{\"path\":\"src/Configuration/Configuration.mdo\"}") //$NON-NLS-1$
        ));
        waitUntil(() -> number("return document.querySelectorAll('.tool-call').length;") == 1, //$NON-NLS-1$
                "tool-call card was not rendered before streaming update"); //$NON-NLS-1$

        panel.updateLastMessageWithReasoning("Финальный текст", "Проверяю файлы"); //$NON-NLS-1$ //$NON-NLS-2$

        waitUntil(() -> booleanValue("return document.querySelector('.message.assistant .message-text') " //$NON-NLS-1$
                        + "&& document.querySelector('.message.assistant .message-text').textContent.indexOf('Финальный текст') >= 0;"), //$NON-NLS-1$
                "streamed message text was not updated"); //$NON-NLS-1$
        assertEquals(1, number("return document.querySelectorAll('.message.assistant .tool-call').length;")); //$NON-NLS-1$
        assertTrue(booleanValue("return document.querySelector('[data-tool-call-id=\"call_stream\"]') !== null;")); //$NON-NLS-1$
        assertTrue(booleanValue("var tool = document.querySelector('[data-tool-call-id=\"call_stream\"]');" //$NON-NLS-1$
                + "var text = document.querySelector('.message.assistant .message-text');" //$NON-NLS-1$
                + "return !!(tool && text && (tool.compareDocumentPosition(text) " //$NON-NLS-1$
                + "& Node.DOCUMENT_POSITION_FOLLOWING));")); //$NON-NLS-1$
    }

    @Test
    public void completedMermaidRendersDuringStreamingAndAfterReload() {
        String partial = "```mermaid\n" + DIAGRAM; //$NON-NLS-1$
        panel.addMessage("AI", partial, true); //$NON-NLS-1$
        waitUntil(() -> DIAGRAM.equals(string("return document.querySelector('pre code')?.textContent;")), //$NON-NLS-1$
                "the open Mermaid fence was not shown as code"); //$NON-NLS-1$
        assertEquals(0, number("return document.querySelectorAll('[data-mermaid], .mermaid-renderer').length;")); //$NON-NLS-1$

        panel.updateLastMessage(partial + "\n```"); //$NON-NLS-1$
        waitUntil(this::isDiagramVisible, "the completed Mermaid fence did not render"); //$NON-NLS-1$
        assertEquals(DIAGRAM, string("return document.querySelector('details code').textContent;")); //$NON-NLS-1$
        assertEquals(DIAGRAM, string("let text; const copy = source => text = source;" //$NON-NLS-1$
                + "window.copyToClipboard = copy; if (window.copyToClipboard !== copy) return null;" //$NON-NLS-1$
                + "document.querySelector('.copy-btn').click(); return text;")); //$NON-NLS-1$

        assertTrue(booleanValue("window.mermaidTestBeforeReload = true; return true;")); //$NON-NLS-1$
        panel.renderAllMessages();
        waitUntil(() -> booleanValue("return !window.mermaidTestBeforeReload;") && isDiagramVisible(), //$NON-NLS-1$
                "the diagram was not restored with the transcript"); //$NON-NLS-1$
        assertEquals(DIAGRAM, string("return document.querySelector('details code').textContent;")); //$NON-NLS-1$
    }

    @Test
    public void invalidMermaidAndBslKeepReadableCode() {
        panel.addMessage("AI", "```mermaid\nunknown diagram syntax\n```\n\n```bsl\nСообщить(1);\n```", true); //$NON-NLS-1$ //$NON-NLS-2$
        waitUntil(() -> number("return document.querySelectorAll('pre code').length;") == 2, //$NON-NLS-1$
                "both original code blocks should be present"); //$NON-NLS-1$
        assertEquals("unknown diagram syntax", string("return document.querySelector('.language-mermaid').textContent;")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Сообщить(1);", string("return document.querySelector('.language-bsl').textContent;")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(0, number("return document.querySelectorAll('.mermaid-diagram, [data-mermaid][data-language=bsl]').length;")); //$NON-NLS-1$
    }

    @Test
    public void mapToolResultRendersDiagramAndSourceLink() {
        String callId = "map_fixture"; //$NON-NLS-1$
        panel.addToolCallCards(List.of(new ToolCallDisplayData(callId, "edt_find_references", "{}"))); //$NON-NLS-1$ //$NON-NLS-2$
        waitUntil(() -> number("return document.querySelectorAll('.tool-call').length;") == 1, //$NON-NLS-1$
                "the map tool card was not created"); //$NON-NLS-1$

        String link = "edf-source:/Test/src/CommonModules/Map/Module.bsl#L11"; //$NON-NLS-1$
        panel.updateToolCallResult(callId, ToolCallStatus.SUCCESS, "Готово", //$NON-NLS-1$
                "```mermaid\n" + DIAGRAM + "\n```\n\n[строка 11](<" + link + ">)", true); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        waitUntil(this::isDiagramVisible, "the diagram did not render inside the tool card"); //$NON-NLS-1$
        assertEquals(link, string("return document.querySelector('.tool-call-result-markdown a').getAttribute('href');")); //$NON-NLS-1$
        assertEquals(1, number("return document.querySelectorAll('.tool-call-result-markdown .mermaid-diagram').length;")); //$NON-NLS-1$
    }

    private boolean isDiagramVisible() {
        return booleanValue("var image = document.querySelector('.mermaid-diagram');" //$NON-NLS-1$
                + "return !!image && image.complete && image.naturalWidth > 0 && image.clientWidth > 0;"); //$NON-NLS-1$
    }

    @Test
    public void duplicateToolCallIdUpdatesExistingCardInsteadOfAppending() {
        panel.addMessage("AI", "", true); //$NON-NLS-1$ //$NON-NLS-2$
        panel.addToolCallCards(List.of(
                new ToolCallDisplayData("call_duplicate", "read_file", //$NON-NLS-1$ //$NON-NLS-2$
                        "{\"path\":\"first.txt\"}") //$NON-NLS-1$
        ));
        waitUntil(() -> number("return document.querySelectorAll('.tool-call').length;") == 1, //$NON-NLS-1$
                "initial tool-call card was not rendered"); //$NON-NLS-1$

        panel.addToolCallCards(List.of(
                new ToolCallDisplayData("call_duplicate", "read_file", //$NON-NLS-1$ //$NON-NLS-2$
                        "{\"path\":\"second.txt\"}") //$NON-NLS-1$
        ));

        drainEvents();
        assertEquals(1, number("return document.querySelectorAll('[data-tool-call-id=\"call_duplicate\"]').length;")); //$NON-NLS-1$
    }

    @Test
    public void renderAllMessagesKeepsToolCardsWithOriginalAssistantTurn() {
        panel.addMessage("AI", "Первый ответ", true); //$NON-NLS-1$ //$NON-NLS-2$
        panel.addToolCallCards(List.of(
                new ToolCallDisplayData("call_first_turn", "glob", //$NON-NLS-1$ //$NON-NLS-2$
                        "{\"pattern\":\"**/*.java\"}") //$NON-NLS-1$
        ));
        waitUntil(() -> number("return document.querySelectorAll('.tool-call').length;") == 1, //$NON-NLS-1$
                "tool-call card was not rendered on first turn"); //$NON-NLS-1$

        panel.addMessage("AI", "Второй ответ", true); //$NON-NLS-1$ //$NON-NLS-2$
        panel.renderAllMessages();
        waitUntil(() -> number("return document.querySelectorAll('.message.assistant').length;") == 2, //$NON-NLS-1$
                "assistant messages were not re-rendered"); //$NON-NLS-1$

        assertEquals(1, number("return document.querySelectorAll('.message.assistant')[0].querySelectorAll('.tool-call').length;")); //$NON-NLS-1$
        assertEquals(0, number("return document.querySelectorAll('.message.assistant')[1].querySelectorAll('.tool-call').length;")); //$NON-NLS-1$
    }

    @Test
    public void finalAssistantMessageStaysAfterToolOnlyTurn() {
        panel.addMessage("AI", "", true); //$NON-NLS-1$ //$NON-NLS-2$
        panel.removeLastMessageIfEmptyAssistant();
        panel.addToolCallCards(List.of(
                new ToolCallDisplayData("call_tool_only", "edit_file", //$NON-NLS-1$ //$NON-NLS-2$
                        "{\"path\":\"plan.md\"}") //$NON-NLS-1$
        ));
        panel.addMessage("AI", "Финальный ответ", true); //$NON-NLS-1$ //$NON-NLS-2$

        waitUntil(() -> number("return document.querySelectorAll('#messages .message.assistant').length;") == 2, //$NON-NLS-1$
                "assistant messages were not rendered"); //$NON-NLS-1$
        waitUntil(() -> number("return document.querySelectorAll('#messages .tool-call').length;") == 1, //$NON-NLS-1$
                "tool-call card was not rendered"); //$NON-NLS-1$

        assertTrue(booleanValue(
                "var assistants = document.querySelectorAll('#messages .message.assistant');" //$NON-NLS-1$
              + "var first = assistants[0];" //$NON-NLS-1$
              + "var second = assistants[1];" //$NON-NLS-1$
              + "var tool = document.querySelector('[data-tool-call-id=\"call_tool_only\"]');" //$NON-NLS-1$
              + "return !!(first && second && tool " //$NON-NLS-1$
              + "&& first.contains(tool) " //$NON-NLS-1$
              + "&& !second.contains(tool) " //$NON-NLS-1$
              + "&& (tool.compareDocumentPosition(second) & Node.DOCUMENT_POSITION_FOLLOWING));")); //$NON-NLS-1$
    }

    private int number(String script) {
        Object value = panel.evaluateScript(script);
        if (value instanceof Number number) {
            return number.intValue();
        }
        return -1;
    }

    private boolean booleanValue(String script) {
        Object value = panel.evaluateScript(script);
        return Boolean.TRUE.equals(value);
    }

    private String string(String script) {
        Object value = panel.evaluateScript(script);
        return value != null ? value.toString() : ""; //$NON-NLS-1$
    }

    private void waitUntil(BooleanSupplier condition, String failureMessage) {
        long deadline = System.currentTimeMillis() + WAIT_TIMEOUT_MS;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            drainEvents();
            try {
                Thread.sleep(25L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError(failureMessage, e);
            }
        }
        throw new AssertionError(failureMessage);
    }

    private void drainEvents() {
        while (display != null && !display.isDisposed() && display.readAndDispatch()) {
            // Drain SWT queue so Browser progress and JavaScript updates settle.
        }
    }
}

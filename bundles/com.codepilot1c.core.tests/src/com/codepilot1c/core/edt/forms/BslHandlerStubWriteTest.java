package com.codepilot1c.core.edt.forms;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.Test;

import com._1c.g5.v8.dt.mcore.Event;
import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.mcore.util.Environments;
import com._1c.g5.v8.dt.metadata.mdclass.ScriptVariant;

import com.codepilot1c.core.edt.forms.BslHandlerStubGenerator.StubText;
import com.codepilot1c.core.edt.forms.BslHandlerStubWriter.StubWriteOutcome;

/**
 * Covers STUB-01 (idempotency, never-overwrite-non-empty-body, rollback-signalling
 * write-failure) and STUB-06 (write-after-export ordering primitive, verify-don't-trust)
 * for {@link BslHandlerStubWriter}, entirely headlessly against an in-memory fake
 * {@link ModuleFileWriter} — no live EDT/BM/OSGi workspace, no {@code IFile}.
 */
public class BslHandlerStubWriteTest {

    private static final String MODULE_PATH = "/Forms/TestForm/Ext/Form/Module.bsl"; //$NON-NLS-1$

    @Test
    public void absentProcedureIsAppendedAndWritten() {
        InMemoryModuleFileWriter writer = new InMemoryModuleFileWriter();
        writer.seed(MODULE_PATH, ""); //$NON-NLS-1$
        BslHandlerStubWriter stubWriter = new BslHandlerStubWriter(writer);
        Event event = createEvent("OnOpen", "ПриОткрытии"); //$NON-NLS-1$ //$NON-NLS-2$
        event.setEnvironments(Environments.ALL_CLIENTS);
        StubText stub = new BslHandlerStubGenerator().generate(event, "FormOnOpen", ScriptVariant.RUSSIAN); //$NON-NLS-1$

        StubWriteOutcome outcome = stubWriter.write(MODULE_PATH, "FormOnOpen", stub, ScriptVariant.RUSSIAN); //$NON-NLS-1$

        assertEquals(StubWriteOutcome.WRITTEN, outcome);
        String stored = writer.read(MODULE_PATH);
        assertEquals(1, countOccurrences(stored, "FormOnOpen")); //$NON-NLS-1$
    }

    @Test
    public void existingNonEmptyBodySameNameIsLeftUntouched() {
        InMemoryModuleFileWriter writer = new InMemoryModuleFileWriter();
        String existingText = "&НаКлиенте\n" //$NON-NLS-1$
                + "Процедура FormOnOpen(Отказ)\n" //$NON-NLS-1$
                + "\tСообщить(\"уже реализовано\");\n" //$NON-NLS-1$
                + "КонецПроцедуры"; //$NON-NLS-1$
        writer.seed(MODULE_PATH, existingText);
        BslHandlerStubWriter stubWriter = new BslHandlerStubWriter(writer);
        Event event = createEvent("OnOpen", "ПриОткрытии"); //$NON-NLS-1$ //$NON-NLS-2$
        event.setEnvironments(Environments.ALL_CLIENTS);
        StubText stub = new BslHandlerStubGenerator().generate(event, "FormOnOpen", ScriptVariant.RUSSIAN); //$NON-NLS-1$

        StubWriteOutcome outcome = stubWriter.write(MODULE_PATH, "FormOnOpen", stub, ScriptVariant.RUSSIAN); //$NON-NLS-1$

        assertEquals(StubWriteOutcome.SKIPPED_EXISTING_WARN, outcome);
        assertEquals(existingText, writer.read(MODULE_PATH));
    }

    @Test
    public void existingDifferentSignatureSameNameIsLeftUntouched() {
        InMemoryModuleFileWriter writer = new InMemoryModuleFileWriter();
        // Same name "FormOnOpen" but a totally different parameter list than the generated stub.
        String existingText = "&НаКлиенте\n" //$NON-NLS-1$
                + "Процедура FormOnOpen(Параметр1, Параметр2, Параметр3)\n" //$NON-NLS-1$
                + "\n" //$NON-NLS-1$
                + "КонецПроцедуры"; //$NON-NLS-1$
        writer.seed(MODULE_PATH, existingText);
        BslHandlerStubWriter stubWriter = new BslHandlerStubWriter(writer);
        Event event = createEvent("OnOpen", "ПриОткрытии"); //$NON-NLS-1$ //$NON-NLS-2$
        event.setEnvironments(Environments.ALL_CLIENTS);
        StubText stub = new BslHandlerStubGenerator().generate(event, "FormOnOpen", ScriptVariant.RUSSIAN); //$NON-NLS-1$

        StubWriteOutcome outcome = stubWriter.write(MODULE_PATH, "FormOnOpen", stub, ScriptVariant.RUSSIAN); //$NON-NLS-1$

        assertEquals(StubWriteOutcome.SKIPPED_EXISTING_WARN, outcome);
        assertEquals(existingText, writer.read(MODULE_PATH));
    }

    @Test
    public void englishGenerationDoesNotDuplicateAnExistingRussianHandler() {
        InMemoryModuleFileWriter writer = new InMemoryModuleFileWriter();
        String original = "&НаКлиенте\nПроцедура ПроверитьИсполнение(Команда)\n"
                + "\tСообщить(\"готово\");\nКонецПроцедуры\n";
        writer.seed(MODULE_PATH, original);
        StubText stub = new BslHandlerStubGenerator().generateCommandAction(
                "ПроверитьИсполнение", ScriptVariant.ENGLISH);
        assertEquals(StubWriteOutcome.SKIPPED_EXISTING_WARN,
                new BslHandlerStubWriter(writer).write(MODULE_PATH, "ПроверитьИсполнение",
                        stub, ScriptVariant.ENGLISH));
        assertEquals(original, writer.read(MODULE_PATH));
    }

    @Test
    public void caseInsensitiveHandlerDeclarationWinsOverASameNamedStub() {
        InMemoryModuleFileWriter writer = new InMemoryModuleFileWriter();
        String original = "procedure Handle(command)\nEndProcedure\n";
        writer.seed(MODULE_PATH, original);
        StubText stub = new BslHandlerStubGenerator().generateCommandAction("HANDLE", ScriptVariant.ENGLISH);
        assertEquals(StubWriteOutcome.SKIPPED_EXISTING_WARN,
                new BslHandlerStubWriter(writer).write(MODULE_PATH, "HANDLE", stub, ScriptVariant.ENGLISH));
        assertEquals(original, writer.read(MODULE_PATH));
    }

    @Test
    public void identicalStubWrittenTwiceIsIdempotent() {
        InMemoryModuleFileWriter writer = new InMemoryModuleFileWriter();
        writer.seed(MODULE_PATH, ""); //$NON-NLS-1$
        BslHandlerStubWriter stubWriter = new BslHandlerStubWriter(writer);
        Event event = createEvent("OnOpen", "ПриОткрытии"); //$NON-NLS-1$ //$NON-NLS-2$
        event.setEnvironments(Environments.ALL_CLIENTS);
        StubText stub = new BslHandlerStubGenerator().generate(event, "FormOnOpen", ScriptVariant.RUSSIAN); //$NON-NLS-1$

        StubWriteOutcome first = stubWriter.write(MODULE_PATH, "FormOnOpen", stub, ScriptVariant.RUSSIAN); //$NON-NLS-1$
        StubWriteOutcome second = stubWriter.write(MODULE_PATH, "FormOnOpen", stub, ScriptVariant.RUSSIAN); //$NON-NLS-1$

        assertEquals(StubWriteOutcome.WRITTEN, first);
        assertEquals(StubWriteOutcome.SKIPPED_EXISTING_WARN, second);
        String stored = writer.read(MODULE_PATH);
        assertEquals(1, countOccurrences(stored, "Процедура FormOnOpen(")); //$NON-NLS-1$
    }

    @Test
    public void writerThrowsOnWriteYieldsWriteFailure() {
        FailingModuleFileWriter writer = new FailingModuleFileWriter();
        writer.seed(MODULE_PATH, ""); //$NON-NLS-1$
        BslHandlerStubWriter stubWriter = new BslHandlerStubWriter(writer);
        Event event = createEvent("OnOpen", "ПриОткрытии"); //$NON-NLS-1$ //$NON-NLS-2$
        event.setEnvironments(Environments.ALL_CLIENTS);
        StubText stub = new BslHandlerStubGenerator().generate(event, "FormOnOpen", ScriptVariant.RUSSIAN); //$NON-NLS-1$

        StubWriteOutcome outcome = stubWriter.write(MODULE_PATH, "FormOnOpen", stub, ScriptVariant.RUSSIAN); //$NON-NLS-1$

        assertEquals(StubWriteOutcome.WRITE_FAILURE, outcome);
    }

    @Test
    public void enConfiguredModuleUsesEnPatternAndDetectsExistingProcedure() {
        InMemoryModuleFileWriter writer = new InMemoryModuleFileWriter();
        // EN-spelled existing procedure; an RU-only pattern would miss this (Pitfall 5).
        String existingText = "&AtClient\n" //$NON-NLS-1$
                + "Procedure FormOnOpen(Cancel)\n" //$NON-NLS-1$
                + "\tMessage(\"already implemented\");\n" //$NON-NLS-1$
                + "EndProcedure"; //$NON-NLS-1$
        writer.seed(MODULE_PATH, existingText);
        BslHandlerStubWriter stubWriter = new BslHandlerStubWriter(writer);
        Event event = createEvent("OnOpen", "ПриОткрытии"); //$NON-NLS-1$ //$NON-NLS-2$
        event.setEnvironments(Environments.ALL_CLIENTS);
        StubText stub = new BslHandlerStubGenerator().generate(event, "FormOnOpen", ScriptVariant.ENGLISH); //$NON-NLS-1$

        StubWriteOutcome outcome = stubWriter.write(MODULE_PATH, "FormOnOpen", stub, ScriptVariant.ENGLISH); //$NON-NLS-1$

        assertEquals(StubWriteOutcome.SKIPPED_EXISTING_WARN, outcome);
        assertEquals(existingText, writer.read(MODULE_PATH));
    }

    @Test
    public void handlerNameInsideCommentOrStringIsTreatedAsAbsentNoFalsePositiveSkip() {
        InMemoryModuleFileWriter writer = new InMemoryModuleFileWriter();
        // "FormOnOpen" appears only inside a comment and inside a string literal of an
        // unrelated procedure — must NOT be treated as an existing declaration.
        String existingText = "&НаКлиенте\n" //$NON-NLS-1$
                + "// See FormOnOpen for details.\n" //$NON-NLS-1$
                + "Процедура ДругаяПроцедура(Параметр)\n" //$NON-NLS-1$
                + "\tСообщить(\"FormOnOpen упомянут тут как текст\");\n" //$NON-NLS-1$
                + "КонецПроцедуры"; //$NON-NLS-1$
        writer.seed(MODULE_PATH, existingText);
        BslHandlerStubWriter stubWriter = new BslHandlerStubWriter(writer);
        Event event = createEvent("OnOpen", "ПриОткрытии"); //$NON-NLS-1$ //$NON-NLS-2$
        event.setEnvironments(Environments.ALL_CLIENTS);
        StubText stub = new BslHandlerStubGenerator().generate(event, "FormOnOpen", ScriptVariant.RUSSIAN); //$NON-NLS-1$

        StubWriteOutcome outcome = stubWriter.write(MODULE_PATH, "FormOnOpen", stub, ScriptVariant.RUSSIAN); //$NON-NLS-1$

        assertEquals(StubWriteOutcome.WRITTEN, outcome);
        String stored = writer.read(MODULE_PATH);
        assertTrue(stored.contains("Процедура FormOnOpen(")); //$NON-NLS-1$
    }

    @Test
    public void regionAwareWriteCreatesExactRegionInRegionlessModule() {
        InMemoryModuleFileWriter writer = new InMemoryModuleFileWriter();
        writer.seed(MODULE_PATH, "Процедура Старая()\nКонецПроцедуры\n"); //$NON-NLS-1$
        BslHandlerStubWriter stubWriter = new BslHandlerStubWriter(writer);
        Event event = createEvent("OnOpen", "ПриОткрытии"); //$NON-NLS-1$ //$NON-NLS-2$
        event.setEnvironments(Environments.ALL_CLIENTS);
        StubText stub = new BslHandlerStubGenerator().generate(event, "FormOnOpen", ScriptVariant.RUSSIAN); //$NON-NLS-1$

        StubWriteOutcome outcome = stubWriter.write(
                MODULE_PATH,
                "FormOnOpen", //$NON-NLS-1$
                stub,
                ScriptVariant.RUSSIAN,
                HandlerRegionTarget.of(FormModuleRegion.FORM_EVENT_HANDLERS));

        assertEquals(StubWriteOutcome.WRITTEN, outcome);
        String stored = writer.read(MODULE_PATH);
        assertTrue(stored.contains("#Область ОбработчикиСобытийФормы")); //$NON-NLS-1$
        assertTrue(stored.indexOf("Процедура FormOnOpen(") < stored.indexOf("#КонецОбласти")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void regionAwareWriteIsByteIdempotent() {
        InMemoryModuleFileWriter writer = new InMemoryModuleFileWriter();
        writer.seed(MODULE_PATH, ""); //$NON-NLS-1$
        BslHandlerStubWriter stubWriter = new BslHandlerStubWriter(writer);
        Event event = createEvent("OnOpen", "ПриОткрытии"); //$NON-NLS-1$ //$NON-NLS-2$
        event.setEnvironments(Environments.ALL_CLIENTS);
        StubText stub = new BslHandlerStubGenerator().generate(event, "FormOnOpen", ScriptVariant.RUSSIAN); //$NON-NLS-1$
        HandlerRegionTarget region = HandlerRegionTarget.of(FormModuleRegion.FORM_EVENT_HANDLERS);

        StubWriteOutcome first = stubWriter.write(
                MODULE_PATH, "FormOnOpen", stub, ScriptVariant.RUSSIAN, region); //$NON-NLS-1$
        String afterFirst = writer.read(MODULE_PATH);
        StubWriteOutcome second = stubWriter.write(
                MODULE_PATH, "FormOnOpen", stub, ScriptVariant.RUSSIAN, region); //$NON-NLS-1$

        assertEquals(StubWriteOutcome.WRITTEN, first);
        assertEquals(StubWriteOutcome.SKIPPED_EXISTING_WARN, second);
        assertEquals(afterFirst, writer.read(MODULE_PATH));
        assertEquals(1, countOccurrences(afterFirst, "#Область ОбработчикиСобытийФормы")); //$NON-NLS-1$
        assertEquals(1, countOccurrences(afterFirst, "Процедура FormOnOpen(")); //$NON-NLS-1$
    }

    @Test
    public void existingProcedureOutsideRegionShortCircuitsBeforePlacement() {
        InMemoryModuleFileWriter writer = new InMemoryModuleFileWriter();
        String existing = "Процедура FormOnOpen()\nКонецПроцедуры\n"; //$NON-NLS-1$
        writer.seed(MODULE_PATH, existing);
        BslHandlerStubWriter stubWriter = new BslHandlerStubWriter(writer);
        Event event = createEvent("OnOpen", "ПриОткрытии"); //$NON-NLS-1$ //$NON-NLS-2$
        StubText stub = new BslHandlerStubGenerator().generate(event, "FormOnOpen", ScriptVariant.RUSSIAN); //$NON-NLS-1$

        StubWriteOutcome outcome = stubWriter.write(
                MODULE_PATH,
                "FormOnOpen", //$NON-NLS-1$
                stub,
                ScriptVariant.RUSSIAN,
                HandlerRegionTarget.of(FormModuleRegion.FORM_EVENT_HANDLERS));

        assertEquals(StubWriteOutcome.SKIPPED_EXISTING_WARN, outcome);
        assertEquals(existing, writer.read(MODULE_PATH));
    }

    @Test
    public void unknownRegionTargetIsByteIdenticalToLegacyOverload() {
        String initial = "Процедура Старая()\nКонецПроцедуры\n\n"; //$NON-NLS-1$
        InMemoryModuleFileWriter legacyWriter = new InMemoryModuleFileWriter();
        legacyWriter.seed(MODULE_PATH, initial);
        InMemoryModuleFileWriter unknownWriter = new InMemoryModuleFileWriter();
        unknownWriter.seed(MODULE_PATH, initial);
        Event event = createEvent("OnOpen", "ПриОткрытии"); //$NON-NLS-1$ //$NON-NLS-2$
        StubText stub = new BslHandlerStubGenerator().generate(event, "FormOnOpen", ScriptVariant.RUSSIAN); //$NON-NLS-1$

        StubWriteOutcome legacy = new BslHandlerStubWriter(legacyWriter)
                .write(MODULE_PATH, "FormOnOpen", stub, ScriptVariant.RUSSIAN); //$NON-NLS-1$
        StubWriteOutcome unknown = new BslHandlerStubWriter(unknownWriter)
                .write(MODULE_PATH, "FormOnOpen", stub, ScriptVariant.RUSSIAN, HandlerRegionTarget.unknown()); //$NON-NLS-1$

        assertEquals(legacy, unknown);
        assertEquals(legacyWriter.read(MODULE_PATH), unknownWriter.read(MODULE_PATH));
    }

    @Test
    public void regionAwareWriteFailureKeepsDocumentedOutcome() {
        FailingModuleFileWriter writer = new FailingModuleFileWriter();
        writer.seed(MODULE_PATH, ""); //$NON-NLS-1$
        Event event = createEvent("OnOpen", "ПриОткрытии"); //$NON-NLS-1$ //$NON-NLS-2$
        StubText stub = new BslHandlerStubGenerator().generate(event, "FormOnOpen", ScriptVariant.RUSSIAN); //$NON-NLS-1$

        StubWriteOutcome outcome = new BslHandlerStubWriter(writer).write(
                MODULE_PATH,
                "FormOnOpen", //$NON-NLS-1$
                stub,
                ScriptVariant.RUSSIAN,
                HandlerRegionTarget.of(FormModuleRegion.FORM_EVENT_HANDLERS));

        assertEquals(StubWriteOutcome.WRITE_FAILURE, outcome);
    }

    @Test
    public void englishVariantWritesEnglishRegionAndRemainsWritten() {
        InMemoryModuleFileWriter writer = new InMemoryModuleFileWriter();
        writer.seed(MODULE_PATH, ""); //$NON-NLS-1$
        Event event = createEvent("OnOpen", "ПриОткрытии"); //$NON-NLS-1$ //$NON-NLS-2$
        event.setEnvironments(Environments.ALL_CLIENTS);
        StubText stub = new BslHandlerStubGenerator().generate(event, "FormOnOpen", ScriptVariant.ENGLISH); //$NON-NLS-1$

        StubWriteOutcome outcome = new BslHandlerStubWriter(writer).write(
                MODULE_PATH,
                "FormOnOpen", //$NON-NLS-1$
                stub,
                ScriptVariant.ENGLISH,
                HandlerRegionTarget.of(FormModuleRegion.FORM_EVENT_HANDLERS));

        assertEquals(StubWriteOutcome.WRITTEN, outcome);
        assertTrue(writer.read(MODULE_PATH).startsWith("#Region FormEventHandlers\n")); //$NON-NLS-1$
        assertTrue(writer.read(MODULE_PATH).endsWith("#EndRegion\n")); //$NON-NLS-1$
    }

    private static int countOccurrences(String haystack, String needle) {
        Pattern pattern = Pattern.compile(Pattern.quote(needle));
        Matcher matcher = pattern.matcher(haystack);
        int count = 0;
        while (matcher.find()) {
            count++;
        }
        return count;
    }

    private static Event createEvent(String nameEn, String nameRu) {
        Event event = McoreFactory.eINSTANCE.createEvent();
        event.setName(nameEn);
        event.setNameRu(nameRu);
        return event;
    }

    /**
     * In-memory {@link ModuleFileWriter} fake backed by a {@link Map}, for headless testing.
     */
    private static class InMemoryModuleFileWriter implements ModuleFileWriter {
        private final Map<String, String> files = new HashMap<>();

        void seed(String path, String content) {
            files.put(path, content);
        }

        @Override
        public String read(String workspacePath) {
            return files.getOrDefault(workspacePath, ""); //$NON-NLS-1$
        }

        @Override
        public void write(String workspacePath, String content) {
            files.put(workspacePath, content);
        }
    }

    /**
     * In-memory fake whose {@link #write(String, String)} always throws, proving
     * {@link BslHandlerStubWriter} converts a thrown write failure into
     * {@link StubWriteOutcome#WRITE_FAILURE} rather than letting the exception escape.
     */
    private static class FailingModuleFileWriter implements ModuleFileWriter {
        private final Map<String, String> files = new HashMap<>();

        void seed(String path, String content) {
            files.put(path, content);
        }

        @Override
        public String read(String workspacePath) {
            return files.getOrDefault(workspacePath, ""); //$NON-NLS-1$
        }

        @Override
        public void write(String workspacePath, String content) {
            throw new RuntimeException("simulated write failure"); //$NON-NLS-1$
        }
    }
}

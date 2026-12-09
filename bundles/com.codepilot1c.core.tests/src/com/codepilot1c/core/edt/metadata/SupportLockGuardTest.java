package com.codepilot1c.core.edt.metadata;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.List;
import java.util.ArrayList;
import java.util.UUID;

import org.junit.Test;

import com.codepilot1c.core.edt.metadata.SupportLockGuard.SupportMode;

/**
 * Негативные контроли гейта #70 (замок поддержки).
 *
 * Гейт, который не умеет ОТКАЗАТЬ, ничего не гейтит: без этих проверок
 * «зелёный» прогон одинаково выглядит и когда замок отбивается, и когда
 * SupportLockGuard молча пропускает всё (fail-open при недоступной
 * support-модели — штатная ветка кода). Поэтому каждая проверка ниже
 * зафиксирована парой «должен отказать» / «должен пропустить».
 */
public class SupportLockGuardTest {

    /** Карта поддержки для теста: uuid -> режим, плюс глобальный замок конфигурации. */
    private static final class FakeLookup implements SupportLockGuard.SupportModeLookup {

        private final Map<String, SupportMode> modes = new HashMap<>();
        private boolean wholeLocked;

        FakeLookup put(String uuid, SupportMode mode) {
            modes.put(uuid, mode);
            return this;
        }

        FakeLookup lockWholeConfiguration() {
            wholeLocked = true;
            return this;
        }

        @Override
        public boolean wholeConfigurationLocked() {
            return wholeLocked;
        }

        @Override
        public SupportMode modeOf(String uuid) {
            return modes.get(uuid);
        }
    }

    // ---------- enforce: ядро гейта ----------

    @Test
    public void замокБезФлагаОтклоняетОперацию() {
        try {
            SupportLockGuard.enforce(SupportMode.CHANGES_NOT_ALLOWED, false, "update_metadata",
                    "CommonModule.ОбщегоНазначения");
            fail("замок обязан отклонить мутацию: без отказа гейт бесполезен");
        } catch (MetadataOperationException e) {
            assertEquals(MetadataOperationCode.SUPPORTED_OBJECT_LOCKED, e.getCode());
        }
    }

    @Test
    public void явныйФлагВладельцаСнимаетЗамок() {
        SupportLockGuard.enforce(SupportMode.CHANGES_NOT_ALLOWED, true, "update_metadata", "X");
    }

    @Test
    public void редактируемыйНаПоддержкеПроходит() {
        SupportLockGuard.enforce(SupportMode.CHANGES_ALLOWED, false, "update_metadata", "X");
    }

    @Test
    public void снятыйСПоддержкиПроходит() {
        SupportLockGuard.enforce(SupportMode.CANCELLED, false, "update_metadata", "X");
    }

    @Test
    public void объектВнеПоддержкиПроходит() {
        SupportLockGuard.enforce(null, false, "update_metadata", "X");
    }

    // ---------- resolveFileMode: определение субъекта ----------

    @Test
    public void модульВнутриЗамкнутогоОбъектаЛовитЗамок() throws IOException {
        Path root = Files.createTempDirectory("qg-lock-");
        Path object = root.resolve("src").resolve("Catalogs").resolve("Vendor");
        Files.createDirectories(object);
        String uuid = "11111111-2222-3333-4444-555555555555";
        writeMdo(object.resolve("Vendor.mdo"), uuid);
        Path module = object.resolve("Ext");
        Files.createDirectories(module);
        Path moduleFile = module.resolve("ObjectModule.bsl");
        Files.writeString(moduleFile, "// код", StandardCharsets.UTF_8);

        FakeLookup lookup = new FakeLookup().put(uuid, SupportMode.CHANGES_NOT_ALLOWED);

        assertEquals("замок владельца распространяется на модуль внутри объекта",
                SupportMode.CHANGES_NOT_ALLOWED,
                SupportLockGuard.resolveFileMode(lookup, root, moduleFile));
    }

    @Test
    public void собственныйОбъектНеПопадаетПодЗамок() throws IOException {
        Path root = Files.createTempDirectory("qg-own-");
        Path object = root.resolve("src").resolve("Catalogs").resolve("Own");
        Files.createDirectories(object);
        writeMdo(object.resolve("Own.mdo"), "99999999-9999-9999-9999-999999999999");
        Path moduleFile = object.resolve("Own.mdo");

        FakeLookup lookup = new FakeLookup().put("11111111-2222-3333-4444-555555555555",
                SupportMode.CHANGES_NOT_ALLOWED);

        assertNull("объекта нет в карте поддержки — гейт обязан молчать",
                SupportLockGuard.resolveFileMode(lookup, root, moduleFile));
    }

    @Test
    public void глобальныйЗамокКонфигурацииНакрываетЛюбойФайл() throws IOException {
        Path root = Files.createTempDirectory("qg-whole-");
        Path any = root.resolve("src").resolve("Catalogs").resolve("Any");
        Files.createDirectories(any);
        Path file = any.resolve("Any.mdo");
        writeMdo(file, "00000000-0000-0000-0000-000000000000");

        assertEquals(SupportMode.CHANGES_NOT_ALLOWED,
                SupportLockGuard.resolveFileMode(new FakeLookup().lockWholeConfiguration(), root, file));
    }

    @Test
    public void файлВнеSrcНеРассматривается() throws IOException {
        Path root = Files.createTempDirectory("qg-outside-");
        Path outside = root.resolve("build");
        Files.createDirectories(outside);
        Path file = outside.resolve("Any.mdo");
        writeMdo(file, "00000000-0000-0000-0000-000000000000");

        assertNull(SupportLockGuard.resolveFileMode(new FakeLookup().lockWholeConfiguration(), root, file));
    }

    @Test public void bothAdaptersRejectExplicitObjectLock() {
        UUID id = UUID.randomUUID();
        for (boolean modern : List.of(false, true)) {
            var lookup = lookup(modern, true, RuntimeMode.CHANGES_ALLOWED, id,
                    List.of(RuntimeMode.CHANGES_NOT_ALLOWED));
            assertEquals(SupportMode.CHANGES_NOT_ALLOWED, lookup.modeOf(id.toString()));
            assertThrows(MetadataOperationException.class, () ->
                    SupportLockGuard.enforce(lookup.modeOf(id.toString()), false, "write_file", "fixture"));
        }
    }

    @Test public void bothAdaptersPermitAllowedAndCancelledObjectModes() {
        UUID id = UUID.randomUUID();
        for (boolean modern : List.of(false, true)) {
            for (RuntimeMode value : List.of(RuntimeMode.CHANGES_ALLOWED, RuntimeMode.CANCELLED)) {
                var lookup = lookup(modern, true, RuntimeMode.CHANGES_ALLOWED, id, List.of(value));
                assertEquals(SupportMode.valueOf(value.name()), lookup.modeOf(id.toString()));
                SupportLockGuard.enforce(lookup.modeOf(id.toString()), false, "write_file", "fixture");
            }
        }
    }

    @Test public void bothAdaptersRetainWholeConfigurationLockAndExplicitOverride() {
        UUID id = UUID.randomUUID();
        for (boolean modern : List.of(false, true)) {
            var lookup = lookup(modern, false, RuntimeMode.CHANGES_NOT_ALLOWED, id, List.of());
            assertTrue(lookup.wholeConfigurationLocked());
            assertThrows(MetadataOperationException.class, () ->
                    SupportLockGuard.enforce(SupportMode.CHANGES_NOT_ALLOWED, false, "write_file", "fixture"));
            SupportLockGuard.enforce(SupportMode.CHANGES_NOT_ALLOWED, true, "write_file", "fixture");
        }
    }

    @Test public void bothAdaptersKeepNormalConfigurationsAndUnknownUuidsEditable() {
        UUID id = UUID.randomUUID();
        for (boolean modern : List.of(false, true)) {
            var lookup = lookup(modern, true, RuntimeMode.CHANGES_NOT_ALLOWED, id,
                    List.of(RuntimeMode.CHANGES_ALLOWED));
            assertFalse(lookup.wholeConfigurationLocked());
            assertNull(lookup.modeOf(UUID.randomUUID().toString()));
        }
    }

    @Test public void bothAdaptersChooseStrictestAcrossAllParents() {
        UUID id = UUID.randomUUID();
        for (boolean modern : List.of(false, true)) {
            var lookup = lookup(modern, true, RuntimeMode.CHANGES_ALLOWED, id,
                    List.of(RuntimeMode.CANCELLED, RuntimeMode.CHANGES_NOT_ALLOWED, RuntimeMode.CHANGES_ALLOWED));
            assertEquals(SupportMode.CHANGES_NOT_ALLOWED, lookup.modeOf(id.toString()));
        }
    }

    @Test public void runtimeApiErrorsStayObservableForTheExistingGuardFallback() {
        LegacyDescription description = new LegacyDescription(true, List.of(), Map.of());
        description.unavailable = true;
        var legacy = SupportModelBridge.legacyLookup(description);
        IllegalStateException oldError = assertThrows(IllegalStateException.class,
                () -> legacy.modeOf(UUID.randomUUID().toString()));
        assertEquals("fixture legacy API unavailable", oldError.getMessage());
        ModernSupport support = new ModernSupport(RuntimeState.NORMAL, List.of());
        support.unavailable = true;
        IllegalStateException newError = assertThrows(IllegalStateException.class,
                () -> SupportModelBridge.distributionLookup(support));
        assertEquals("fixture modern API unavailable", newError.getMessage());
    }

    @Test public void modernSnapshotDoesNotRetainMutableBmCollections() {
        UUID id = UUID.randomUUID();
        List<ModernItem> items = new ArrayList<>();
        items.add(new ModernItem(id, RuntimeMode.CHANGES_NOT_ALLOWED));
        var lookup = SupportModelBridge.distributionLookup(new ModernSupport(RuntimeState.NORMAL,
                List.of(new ModernParent(new ModernRules(RuntimeMode.CHANGES_ALLOWED), items))));
        items.clear();
        assertEquals(SupportMode.CHANGES_NOT_ALLOWED, lookup.modeOf(id.toString()));
    }

    private static SupportLockGuard.SupportModeLookup lookup(boolean modern, boolean normal,
            RuntimeMode rule, UUID id, List<RuntimeMode> modes) {
        if (!modern) {
            return SupportModelBridge.legacyLookup(new LegacyDescription(normal,
                    List.of(new LegacyParent(rule)), Map.of(id, modes)));
        }
        List<ModernParent> parents = new ArrayList<>();
        if (modes.isEmpty()) parents.add(new ModernParent(new ModernRules(rule), List.of()));
        for (RuntimeMode mode : modes) {
            parents.add(new ModernParent(new ModernRules(rule), List.of(new ModernItem(id, mode))));
        }
        return SupportModelBridge.distributionLookup(new ModernSupport(
                normal ? RuntimeState.NORMAL : RuntimeState.RESTRICTED, parents));
    }

    public enum RuntimeMode { CHANGES_NOT_ALLOWED, CHANGES_ALLOWED, CANCELLED }
    public enum RuntimeState { NORMAL, RESTRICTED }
    public record LegacyParent(RuntimeMode mode) {
        public RuntimeMode getNewObjectMode() { return mode; }
    }
    public static class LegacyDescription {
        boolean unavailable;
        private final boolean normal;
        private final List<LegacyParent> parents;
        private final Map<UUID, List<RuntimeMode>> modes;
        LegacyDescription(boolean normal, List<LegacyParent> parents, Map<UUID, List<RuntimeMode>> modes) {
            this.normal = normal;
            this.parents = parents;
            this.modes = modes;
        }
        public boolean isNormalConfiguration() { return normal; }
        public List<LegacyParent> getParents() { return parents; }
        public List<RuntimeMode> getUserSupportMode(UUID id) {
            if (unavailable) throw new IllegalStateException("fixture legacy API unavailable");
            return modes.getOrDefault(id, List.of());
        }
    }
    public record ModernRules(RuntimeMode warningMode) {
        public RuntimeMode getNewObjectsWithWarningMode() { return warningMode; }
    }
    public record ModernItem(UUID id, RuntimeMode mode) {
        public UUID getUserId() { return id; }
        public RuntimeMode getUserMode() { return mode; }
    }
    public record ModernParent(ModernRules rules, List<ModernItem> items) {
        public ModernRules getRules() { return rules; }
        public List<ModernItem> getItems() { return items; }
    }
    public static class ModernSupport {
        boolean unavailable;
        private final RuntimeState state;
        private final List<ModernParent> parents;
        ModernSupport(RuntimeState state, List<ModernParent> parents) {
            this.state = state;
            this.parents = parents;
        }
        public RuntimeState getFileState() { return state; }
        public List<ModernParent> getParentConfigurationInfos() {
            if (unavailable) throw new IllegalStateException("fixture modern API unavailable");
            return parents;
        }
    }

    private static void writeMdo(Path path, String uuid) throws IOException {
        Files.writeString(path,
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<mdclass:Catalog xmlns:mdclass=\"http://g5.1c.ru/v8/dt/metadata/mdclass\" uuid=\""
                        + uuid + "\">\n  <name>Test</name>\n</mdclass:Catalog>\n",
                StandardCharsets.UTF_8);
    }
}

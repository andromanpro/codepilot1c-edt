package com.codepilot1c.core.tools.metadata;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IResourceVisitor;
import org.eclipse.core.runtime.Path;
import org.junit.Test;

import com.codepilot1c.core.edt.metadata.EdtMetadataGateway;
import com.codepilot1c.core.edt.runtime.EdtToolErrorCode;
import com.codepilot1c.core.edt.runtime.EdtToolException;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

public class EdtProjectAnalysisSupportUnicodeTest {

    @Test public void compactSearchPreservesWhitespaceCoordinatesAndGlobalPagination() {
        Map<String,String> files = new LinkedHashMap<>();
        files.put("CommonModules/One/Module.bsl", "  Needle one\n  Needle two\n");
        files.put("CommonModules/Two/Module.bsl", "    Needle three  \n");
        EdtProjectAnalysisSupport support = support(files);
        JsonObject first = support.searchInCode(PROJECT, "needle", "text", "modules", true, 2, 0, "saved");
        assertEquals(2, first.getAsJsonArray("results").size());
        assertTrue(first.get("has_more").getAsBoolean());
        assertEquals(2, first.get("next_offset").getAsInt());
        JsonObject row = first.getAsJsonArray("results").get(0).getAsJsonObject();
        assertEquals("  Needle one", row.get("text").getAsString());
        assertEquals(3, row.get("column").getAsInt());
        assertEquals(1, row.get("line").getAsInt());
        JsonObject next = support.searchInCode(PROJECT, "needle", "text", "modules", true, 2, 2, "saved");
        assertEquals(1, next.getAsJsonArray("results").size());
        assertEquals("    Needle three  ", next.getAsJsonArray("results").get(0).getAsJsonObject().get("text").getAsString());
        assertEquals(3, next.get("total_results").getAsInt());
        assertTrue(!next.get("has_more").getAsBoolean());
    }

    @Test public void compactSearchIncludesDcsSourceAndRejectsInvalidArguments() {
        String path = "Reports/Total/Templates/Main/Template.dcs";
        EdtProjectAnalysisSupport support = support(Map.of(path, "<query>SELECT Total</query>\n"));
        JsonObject result = support.searchInCode(PROJECT, "SELECT", "text", "dcs", true, 1, 0, "saved");
        assertEquals(path, result.getAsJsonArray("results").get(0).getAsJsonObject().get("file_path").getAsString());
        assertThrows(EdtToolException.class, () -> support.searchInCode(PROJECT, "[", "regex", "all", true, 1, 0, "saved"));
        assertThrows(EdtToolException.class, () -> support.searchInCode(PROJECT, "x", "text", "unknown", true, 1, 0, "saved"));
        assertThrows(EdtToolException.class, () -> support.searchInCode(PROJECT, "x", "text", "all", true, 0, 0, "saved"));
    }

    private static final String PROJECT = "ДО.Артель"; //$NON-NLS-1$
    private static final String FIRST_PATH = "Catalogs/Тест/Forms/Форма1/Module.bsl"; //$NON-NLS-1$
    private static final String SECOND_PATH = "Catalogs/Тест/Forms/Форма2/Module.bsl"; //$NON-NLS-1$
    private static final String HEALTH_PATH = "HTTPServices/ар_аи_health/Module.bsl"; //$NON-NLS-1$
    private static final String DUPLICATE_METHOD_FQN = "Catalog.Тест.Module.Обработать"; //$NON-NLS-1$
    private static final String MODULE_TEXT = """
            #Область ПрограммныйИнтерфейс

            // Тестовый метод.
            Функция Обработать() Экспорт
                Возврат Помощник();
            КонецФункции

            #КонецОбласти

            #Область СлужебныеПроцедурыИФункции

            Процедура Помощник()
            КонецПроцедуры

            #КонецОбласти
            """;
    private static final String HEALTH_MODULE_TEXT = """
            #Область ОбработкаЗапросов

            Функция HealthGETЗапрос(Запрос)

                ТелоОтвета = Новый Структура;
                ТелоОтвета.Вставить("status", "ok");
                ТелоОтвета.Вставить("service", "artel-1c");
                ТелоОтвета.Вставить("version", "0.1.0");
                ТелоОтвета.Вставить("artel", ДиагностикаАртели());

                Ответ = Новый HTTPСервисОтвет(200);
                Ответ.Заголовки.Вставить("Content-Type", "application/json; charset=utf-8");
                Ответ.УстановитьТелоИзСтроки(
                    ар_аи_АртельИнтеграция.ЗначениеВJSON(ТелоОтвета),
                    КодировкаТекста.UTF8);

                Возврат Ответ;

            КонецФункции

            #КонецОбласти

            #Область СлужебныеПроцедурыИФункции

            Функция ДиагностикаАртели()

                Результат = Новый Структура;

                Попытка
                    Диагностика = ар_аи_АртельБоты.ДиагностикаНастроекБотов();
                    НастройкиБотов = Новый Структура;
                    НастройкиБотов.Вставить("enabled", Диагностика.АртельВключена);
                    НастройкиБотов.Вставить("ready", Диагностика.Готово);
                    НастройкиБотов.Вставить("message", Диагностика.Сообщение);
                    НастройкиБотов.Вставить("backend_url_configured", ЗначениеЗаполнено(Диагностика.BackendURL));
                    НастройкиБотов.Вставить("tenant_id_configured", ЗначениеЗаполнено(Диагностика.TenantID));
                    НастройкиБотов.Вставить("personal_bot_creation_ready", Диагностика.Готово);
                    Результат.Вставить("bot_settings", НастройкиБотов);
                Исключение
                    Результат.Вставить("bot_settings_error", КраткоеПредставлениеОшибки(ИнформацияОбОшибке()));
                КонецПопытки;

                Попытка
                    ПараметрыКлиента = ар_аи_АртельВызовСервера.ПараметрыКлиента();
                    КлиентскиеПараметры = Новый Структура;
                    КлиентскиеПараметры.Вставить("used", ПараметрыКлиента.Используется);
                    КлиентскиеПараметры.Вставить("delivery_mode", ПараметрыКлиента.РежимДоставкиСообщений);
                    КлиентскиеПараметры.Вставить("master_bot_si_id", ПараметрыКлиента.ИдентификаторМастерБотаСВ);
                    КлиентскиеПараметры.Вставить("master_bot_si_id_configured", ЗначениеЗаполнено(ПараметрыКлиента.ИдентификаторМастерБотаСВ));
                    КлиентскиеПараметры.Вставить("personal_bot_count", ПараметрыКлиента.ПерсональныеБотыСВ.Количество());
                    Результат.Вставить("client_parameters", КлиентскиеПараметры);
                Исключение
                    Результат.Вставить("client_parameters_error", КраткоеПредставлениеОшибки(ИнформацияОбОшибке()));
                КонецПопытки;

                Возврат Результат;

            КонецФункции

            #КонецОбласти
            """;

    @Test
    public void moduleStructureParsesCapitalizedRussianDeclarationsAndReturnsStableShape() {
        EdtProjectAnalysisSupport support = support(Map.of(FIRST_PATH, MODULE_TEXT));

        JsonObject result = support.moduleStructure(PROJECT, FIRST_PATH, true);

        assertEquals("ok", result.get("status").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(FIRST_PATH, result.getAsJsonObject("module").get("file_path").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(2, result.get("total_methods").getAsInt()); //$NON-NLS-1$
        assertEquals(1, result.get("total_exports").getAsInt()); //$NON-NLS-1$
        assertEquals(2, result.getAsJsonArray("sections").size()); //$NON-NLS-1$
        assertEquals(1, result.getAsJsonArray("calls").size()); //$NON-NLS-1$

        JsonObject method = result.getAsJsonArray("methods").get(0).getAsJsonObject(); //$NON-NLS-1$
        assertEquals(Set.of(
                "fqn", "name", "kind", "signature", "startLine", "endLine", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
                "exported", "documentation", "filePath", "fileUri"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                method.keySet());
        assertEquals("Обработать", method.get("name").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(method.get("exported").getAsBoolean()); //$NON-NLS-1$
        assertEquals("Тестовый метод.", method.get("documentation").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void hierarchyUsesModulePathIdentityAndRejectsAmbiguousLegacyFqn() {
        Map<String, String> files = new LinkedHashMap<>();
        files.put(FIRST_PATH, MODULE_TEXT);
        files.put(SECOND_PATH, MODULE_TEXT);
        EdtProjectAnalysisSupport support = support(files);

        EdtToolException ambiguous = assertThrows(EdtToolException.class,
                () -> support.methodCallHierarchy(PROJECT, DUPLICATE_METHOD_FQN, "", "both", 1)); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(EdtToolErrorCode.INVALID_ARGUMENT, ambiguous.getCode());
        assertTrue(ambiguous.getMessage().contains("modulePath")); //$NON-NLS-1$

        JsonObject result = support.methodCallHierarchy(
                PROJECT,
                DUPLICATE_METHOD_FQN,
                "src/" + FIRST_PATH, //$NON-NLS-1$
                "both", //$NON-NLS-1$
                1);

        JsonObject root = result.getAsJsonObject("root"); //$NON-NLS-1$
        assertEquals(FIRST_PATH, root.get("file_path").getAsString()); //$NON-NLS-1$
        assertEquals("Обработать", root.get("name").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        JsonArray callees = result.getAsJsonArray("callees"); //$NON-NLS-1$
        assertEquals(1, callees.size());
        assertEquals(FIRST_PATH, callees.get(0).getAsJsonObject().get("file_path").getAsString()); //$NON-NLS-1$
        assertEquals("Помощник", callees.get(0).getAsJsonObject().get("name").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(0, result.getAsJsonArray("callers").size()); //$NON-NLS-1$

        JsonObject second = support.moduleStructure(PROJECT, SECOND_PATH, false);
        assertEquals(SECOND_PATH, second.getAsJsonObject("module").get("file_path").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void moduleStructureReturnsExactHealthModuleRanges() {
        EdtProjectAnalysisSupport support = support(Map.of(HEALTH_PATH, HEALTH_MODULE_TEXT));

        JsonObject result = support.moduleStructure(PROJECT, HEALTH_PATH, true);

        JsonArray sections = result.getAsJsonArray("sections"); //$NON-NLS-1$
        assertRange(sections.get(0).getAsJsonObject(), 1, 21);
        assertRange(sections.get(1).getAsJsonObject(), 23, 60);
        JsonArray methods = result.getAsJsonArray("methods"); //$NON-NLS-1$
        assertRange(methods.get(0).getAsJsonObject(), 3, 19);
        assertRange(methods.get(1).getAsJsonObject(), 25, 58);
        JsonObject localCall = result.getAsJsonArray("calls").asList().stream() //$NON-NLS-1$
                .map(JsonElement::getAsJsonObject)
                .filter(call -> "ДиагностикаАртели".equals(call.get("calleeName").getAsString())) //$NON-NLS-1$ //$NON-NLS-2$
                .findFirst()
                .orElseThrow();
        assertEquals(9, localCall.get("line").getAsInt()); //$NON-NLS-1$
    }

    @Test
    public void moduleStructureMatchesUnicodeEndDeclarationsWithSemicolonsAndCrLf() {
        String source = HEALTH_MODULE_TEXT
                .replace("КонецФункции", "КонецФункции; // end") //$NON-NLS-1$ //$NON-NLS-2$
                .replace("#КонецОбласти", "#КонецОбласти; // end") //$NON-NLS-1$ //$NON-NLS-2$
                .replace("\n", "\r\n"); //$NON-NLS-1$ //$NON-NLS-2$
        EdtProjectAnalysisSupport support = support(Map.of(HEALTH_PATH, source));

        JsonObject result = support.moduleStructure(PROJECT, HEALTH_PATH, false);

        JsonArray sections = result.getAsJsonArray("sections"); //$NON-NLS-1$
        assertRange(sections.get(0).getAsJsonObject(), 1, 21);
        assertRange(sections.get(1).getAsJsonObject(), 23, 60);
        JsonArray methods = result.getAsJsonArray("methods"); //$NON-NLS-1$
        assertRange(methods.get(0).getAsJsonObject(), 3, 19);
        assertRange(methods.get(1).getAsJsonObject(), 25, 58);
    }

    @Test
    public void projectCallGraphReturnsDeterministicPathQualifiedDirectEdges() {
        Map<String, String> files = new LinkedHashMap<>();
        files.put(FIRST_PATH, MODULE_TEXT);
        files.put(SECOND_PATH, MODULE_TEXT);
        EdtProjectAnalysisSupport support = support(files);

        JsonObject first = support.projectCallGraph(PROJECT, FIRST_PATH);
        JsonObject second = support.projectCallGraph(PROJECT, FIRST_PATH);

        assertEquals(first, second);
        assertEquals(2, first.get("project_total_modules").getAsInt()); //$NON-NLS-1$
        assertEquals(4, first.get("project_total_methods").getAsInt()); //$NON-NLS-1$
        assertEquals(2, first.get("total_methods").getAsInt()); //$NON-NLS-1$
        assertEquals(1, first.get("total_edges").getAsInt()); //$NON-NLS-1$
        JsonObject edge = first.getAsJsonArray("edges").get(0).getAsJsonObject(); //$NON-NLS-1$
        assertEquals(FIRST_PATH, edge.getAsJsonObject("source").get("file_path").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Обработать", edge.getAsJsonObject("source").get("method_name").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals(FIRST_PATH, edge.getAsJsonObject("target").get("file_path").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Помощник", edge.getAsJsonObject("target").get("method_name").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals("same_module", edge.get("resolution").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void qualifiedCommonCallsResolveSameNamedExportsWithoutLinkingObjectMethods() {
        String first = "CommonModules/ПодготовкаФормы/Module.bsl";
        String second = "CommonModules/ЭлементыФормы/Module.bsl";
        String third = "CommonModules/ПостороннийМодуль/Module.bsl";
        EdtProjectAnalysisSupport support = support(Map.of(
                FIRST_PATH, """
                        Процедура Обработать()
                            ПодготовкаФормы.ДобавитьНадпись(ЭтаФорма);
                            Объект.ДобавитьНадпись(ЭтаФорма);
                            НайтиОбъект(). ДобавитьНадпись(ЭтаФорма);
                            // ПостороннийМодуль.ДобавитьНадпись();
                            Текст = "ПостороннийМодуль.ДобавитьНадпись()";
                            ПостороннийМодуль.СлужебныйМетод();
                        КонецПроцедуры
                        """,
                first, """
                        Процедура ДобавитьНадпись(Форма) Экспорт
                            ЭлементыФормы.ДобавитьНадпись(Форма.Элементы);
                        КонецПроцедуры
                        """,
                second, """
                        Процедура ДобавитьНадпись(Коллекция) Экспорт
                        КонецПроцедуры
                        """,
                third, """
                        Процедура ДобавитьНадпись() Экспорт
                        КонецПроцедуры
                        Процедура СлужебныйМетод()
                        КонецПроцедуры
                        """));

        JsonArray callees = support.methodCallHierarchy(PROJECT, DUPLICATE_METHOD_FQN, FIRST_PATH, "callees", 2)
                .getAsJsonArray("callees");
        assertEquals(2, callees.size());
        assertEquals(first, callees.get(0).getAsJsonObject().get("file_path").getAsString());
        assertEquals(second, callees.get(1).getAsJsonObject().get("file_path").getAsString());
        JsonObject edge = support.projectCallGraph(PROJECT, FIRST_PATH).getAsJsonArray("edges").get(0)
                .getAsJsonObject();
        assertEquals("qualified_common_module", edge.get("resolution").getAsString());
        assertEquals("[2]", edge.getAsJsonArray("lines").toString());
    }

    @Test(timeout = 5000L)
    public void projectCallGraphProcessesLargeModuleWithoutQuadraticTimeout() {
        StringBuilder source = new StringBuilder("#Область Методы\n"); //$NON-NLS-1$
        for (int method = 0; method < 300; method++) {
            source.append("Функция Метод").append(method).append("()\n"); //$NON-NLS-1$ //$NON-NLS-2$
            if (method < 299) {
                source.append("    Метод").append(method + 1).append("();\n"); //$NON-NLS-1$ //$NON-NLS-2$
            }
            for (int line = 0; line < 20; line++) {
                source.append("    Значение = ").append(line).append(";\n"); //$NON-NLS-1$ //$NON-NLS-2$
            }
            source.append("КонецФункции\n\n"); //$NON-NLS-1$
        }
        source.append("#КонецОбласти\n"); //$NON-NLS-1$
        EdtProjectAnalysisSupport support = support(Map.of(FIRST_PATH, source.toString()));

        JsonObject result = support.projectCallGraph(PROJECT, ""); //$NON-NLS-1$

        assertEquals(300, result.get("total_methods").getAsInt()); //$NON-NLS-1$
        assertEquals(299, result.get("total_edges").getAsInt()); //$NON-NLS-1$
    }

    @Test
    public void toolSchemasDocumentPathQualifiedSelectors() {
        JsonObject structureSchema = JsonParser.parseString(
                new GetModuleStructureTool().getParameterSchema()).getAsJsonObject();
        JsonObject hierarchySchema = JsonParser.parseString(
                new GetMethodCallHierarchyTool().getParameterSchema()).getAsJsonObject();
        JsonObject graphSchema = JsonParser.parseString(
                new GetProjectCallGraphTool().getParameterSchema()).getAsJsonObject();

        assertTrue(structureSchema.getAsJsonObject("properties") //$NON-NLS-1$
                .getAsJsonObject("moduleFqn") //$NON-NLS-1$
                .get("description").getAsString().contains("file_path")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(hierarchySchema.getAsJsonObject("properties").has("modulePath")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(2, hierarchySchema.getAsJsonArray("required").size()); //$NON-NLS-1$
        assertTrue(graphSchema.getAsJsonObject("properties").has("modulePath")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(1, graphSchema.getAsJsonArray("required").size()); //$NON-NLS-1$
    }

    private void assertRange(JsonObject object, int startLine, int endLine) {
        String startKey = object.has("startLine") ? "startLine" : "start_line"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        String endKey = object.has("endLine") ? "endLine" : "end_line"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals(startLine, object.get(startKey).getAsInt());
        assertEquals(endLine, object.get(endKey).getAsInt());
    }

    private EdtProjectAnalysisSupport support(Map<String, String> sourceFiles) {
        IProject project = project(sourceFiles);
        return new EdtProjectAnalysisSupport(new EdtMetadataGateway() {
            @Override
            public IProject resolveProject(String projectName) {
                return project;
            }
        });
    }

    private IProject project(Map<String, String> sourceFiles) {
        IProject[] projectRef = new IProject[1];
        Map<String, IFile> files = new LinkedHashMap<>();
        IProject project = (IProject) Proxy.newProxyInstance(
                getClass().getClassLoader(),
                new Class<?>[] {IProject.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getName" -> PROJECT; //$NON-NLS-1$
                    case "exists", "isOpen" -> Boolean.TRUE; //$NON-NLS-1$ //$NON-NLS-2$
                    case "getType" -> Integer.valueOf(IResource.PROJECT); //$NON-NLS-1$
                    case "getFullPath" -> new Path("/" + PROJECT); //$NON-NLS-1$ //$NON-NLS-2$
                    case "getFile" -> files.get(normalizeRequestedPath(String.valueOf(args[0]))); //$NON-NLS-1$
                    case "accept" -> { //$NON-NLS-1$
                        if (args[0] instanceof IResourceVisitor visitor) {
                            for (IFile file : files.values()) {
                                visitor.visit(file);
                            }
                        }
                        yield null;
                    }
                    case "hashCode" -> Integer.valueOf(System.identityHashCode(proxy)); //$NON-NLS-1$
                    case "equals" -> Boolean.valueOf(proxy == args[0]); //$NON-NLS-1$
                    default -> defaultValue(method.getReturnType());
                });
        projectRef[0] = project;
        sourceFiles.forEach((path, text) -> files.put(path, file(projectRef[0], path, text)));
        return project;
    }

    private IFile file(IProject project, String relativePath, String text) {
        String name = relativePath.substring(relativePath.lastIndexOf('/') + 1);
        return (IFile) Proxy.newProxyInstance(
                getClass().getClassLoader(),
                new Class<?>[] {IFile.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getName" -> name; //$NON-NLS-1$
                    case "getFileExtension" -> name.substring(name.lastIndexOf('.') + 1);
                    case "getProject" -> project; //$NON-NLS-1$
                    case "getType" -> Integer.valueOf(IResource.FILE); //$NON-NLS-1$
                    case "exists" -> Boolean.TRUE; //$NON-NLS-1$
                    case "getFullPath" -> new Path("/" + PROJECT + "/src/" + relativePath); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    case "getLocation" -> new Path("/tmp/" + PROJECT + "/src/" + relativePath); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    case "getContents" -> new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)); //$NON-NLS-1$
                    case "hashCode" -> Integer.valueOf(System.identityHashCode(proxy)); //$NON-NLS-1$
                    case "equals" -> Boolean.valueOf(proxy == args[0]); //$NON-NLS-1$
                    default -> defaultValue(method.getReturnType());
                });
    }

    private String normalizeRequestedPath(String path) {
        return path.startsWith("src/") ? path.substring(4) : path; //$NON-NLS-1$
    }

    private Object defaultValue(Class<?> type) {
        if (type == boolean.class) {
            return Boolean.FALSE;
        }
        if (type == int.class) {
            return Integer.valueOf(0);
        }
        if (type == long.class) {
            return Long.valueOf(0L);
        }
        return null;
    }
}

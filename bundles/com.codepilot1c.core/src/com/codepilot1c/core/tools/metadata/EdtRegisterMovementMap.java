/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.core.tools.metadata;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;

import com.codepilot1c.core.edt.ast.EdtAstException;
import com.codepilot1c.core.edt.ast.EdtAstServices;
import com.codepilot1c.core.edt.ast.FindReferencesRequest;
import com.codepilot1c.core.edt.ast.ReferenceSearchResult;
import com.codepilot1c.core.edt.lang.BslMethodBodyRequest;
import com.codepilot1c.core.edt.lang.BslMethodInfo;
import com.codepilot1c.core.edt.lang.BslModuleMethodsRequest;
import com.codepilot1c.core.edt.lang.BslPositionRequest;
import com.codepilot1c.core.edt.lang.BslSemanticService;
import com.codepilot1c.core.edt.metadata.EdtMetadataGateway;
import com.codepilot1c.core.tools.ToolResult;
import com.google.gson.JsonObject;

/** Read-only map of accumulation-register membership and supported static BSL evidence. */
public final class EdtRegisterMovementMap {
    private static final String NAME = "[\\p{L}_][\\p{L}\\p{N}_]*";
    private static final Pattern REGISTER = rule("AccumulationRegister\\.(" + NAME + ")");
    private static final Pattern DOCUMENT = rule("Document\\.(" + NAME + ")");
    private static final Pattern FIRST_PARAMETER = rule("\\(\\h*(?:(?:Знач|Val)\\h+)?(" + NAME + ")\\h*[,)]");
    private static final String WRITE = "\\h*\\.\\h*(?:Записывать|Write)\\h*=\\h*(?:Истина|True)\\h*;";
    private static final int PREVIEW_LIMIT = 40;

    private final EdtProjectAnalysisSupport sources = new EdtProjectAnalysisSupport(new EdtMetadataGateway());
    private final BslSemanticService bsl = new BslSemanticService();

    public ToolResult collect(FindReferencesRequest request) {
        request.validate();
        var register = REGISTER.matcher(request.getObjectFqn());
        if (!register.matches()) {
            throw new IllegalArgumentException("register_map requires AccumulationRegister.<name>");
        }
        IProject project = sources.resolveExistingProject(request.getProjectName());
        String registerName = register.group(1);
        ReferenceSearchResult references = EdtAstServices.getInstance().findReferences(request);
        String query = "(?U)^(?!\\h*//).*\\b" + Pattern.quote(registerName) + "\\b";
        JsonObject search = sources.searchInCode(project.getName(), query, "regex", "modules", true,
                request.getLimit(), 0, "saved");
        Map<String, String> recorders = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        Set<Location> indexed = new LinkedHashSet<>();
        for (var reference : references.getReferences()) {
            var document = DOCUMENT.matcher(reference.getPath());
            if ("Metadata".equals(reference.getCategory()) && "registerRecords".equals(reference.getSnippet())
                    && document.matches()) {
                recorders.put(document.group(1), reference.getPath());
            } else if ("BSL".equals(reference.getCategory())) {
                indexed.add(new Location(reference.getPath(), reference.getLine()));
            }
        }

        List<Fact> facts = new ArrayList<>();
        Set<String> partial = new LinkedHashSet<>();
        for (var recorder : recorders.entrySet()) {
            String document = recorder.getKey();
            IFile file = project.getFile("src/Documents/" + document + "/" + document + ".mdo");
            SourceLine evidence = findMembership(file, request.getObjectFqn());
            if (evidence == null) {
                partial.add("recorder_source_unavailable: " + recorder.getValue());
            }
            facts.add(new Fact("movement_membership", recorder.getValue(), null, null,
                    evidence == null ? List.of() : List.of(evidence)));
        }

        var patterns = new MovementPatterns(registerName);
        Map<String, List<String>> savedLines = new HashMap<>();
        Map<String, List<BslMethodInfo>> methods = new HashMap<>();
        Set<EdtProjectAnalysisSupport.SavedCall> savedCalls = null;
        for (var item : search.getAsJsonArray("results")) {
            JsonObject hit = item.getAsJsonObject();
            String path = hit.get("file_path").getAsString();
            int line = hit.get("line").getAsInt();
            String text = hit.get("text").getAsString();
            IFile file = project.getFile("src/" + path);
            if (!text.equals(lineAt(savedLines.computeIfAbsent(path, key -> readLines(file)), line))) {
                partial.add("source_changed: " + path);
                continue;
            }
            SourceLine location = sourceLine(file, line, text);
            String owner = recorderOwner(recorders, path);
            String code = text.stripLeading();
            String kind = patterns.kind(code, owner != null,
                    indexed.contains(new Location(file.getFullPath().toString(), line)));
            if (owner == null) owner = path;
            String method = methodAt(project.getName(), path, line, methods, partial);
            var call = patterns.call().matcher(text);
            if (kind.equals("mention") && !owner.equals(path) && call.find()) {
                if (savedCalls == null) savedCalls = sources.callsToExportedCommonMethods(project);
                Fact indirect = resolveIndirect(project, owner, path, method, location, call.toMatchResult(),
                        savedCalls, partial);
                if (indirect != null) {
                    facts.add(indirect);
                    continue;
                }
            }
            facts.add(new Fact(kind, owner, method, null, List.of(location)));
        }

        boolean truncated = references.isTruncated() || search.get("truncated").getAsBoolean();
        if (!references.isMetadataIndexAvailable()) partial.add("metadata_index_unavailable");
        if (!references.isBslSearchCompleted()) partial.add("semantic_search_incomplete");
        if (truncated) partial.add("search_limit_reached");
        Coverage coverage = new Coverage(references.isBslSearchCompleted(), references.isMetadataIndexAvailable(),
                truncated, List.copyOf(partial), List.of(
                        "Прямые признаки в модуле объекта документа и один явно указанный общий модуль.",
                        "Для вызова проверяется первый аргумент. Остальные способы передачи и динамические вызовы могут остаться упоминаниями.",
                        "Движения в базе подтверждаются отдельным прогоном 1С."), false);
        String mermaid = diagram(registerName, facts);
        JsonObject data = EdtProjectAnalysisSupport.GSON.toJsonTree(
                new Result(project.getName(), request.getObjectFqn(), facts, coverage, mermaid)).getAsJsonObject();
        return ToolResult.success(markdown(request.getObjectFqn(), mermaid, facts, coverage),
                ToolResult.ToolResultType.SEARCH_RESULTS, data);
    }

    private String methodAt(String project, String path, int line,
            Map<String, List<BslMethodInfo>> cache, Set<String> partial) {
        List<BslMethodInfo> methods = cache.computeIfAbsent(path, file -> {
            try {
                var result = bsl.listMethods(new BslModuleMethodsRequest(project, file, null, null, 500, 0));
                if (result.isHasMore()) partial.add("method_index_truncated: " + file);
                return result.getItems();
            } catch (EdtAstException e) {
                partial.add("method_index_unavailable: " + file + " (" + e.getCode() + ")");
                return List.of();
            }
        });
        return methods.stream().filter(method -> method.getStartLine() <= line && line <= method.getEndLine())
                .map(BslMethodInfo::getName).findFirst().orElse(null);
    }

    private Fact resolveIndirect(IProject project, String owner, String path, String method, SourceLine caller,
            MatchResult call, Set<EdtProjectAnalysisSupport.SavedCall> savedCalls, Set<String> partial) {
        String module = call.group(1);
        String name = call.group(2);
        String targetPath = "CommonModules/" + module + "/Module.bsl";
        IFile target = project.getFile("src/" + targetPath);
        if (!target.exists()) return null;
        try {
            var symbol = bsl.getSymbolAtPosition(new BslPositionRequest(
                    project.getName(), path, caller.line(), call.start(2) + 1));
            String resolved = org.eclipse.emf.common.util.URI.createURI(symbol.getElementUri()).toPlatformString(true);
            boolean semantic = target.getFullPath().toString().equals(resolved)
                    && name.equalsIgnoreCase(symbol.getSymbolName());
            // Some EDT versions retain a DynamicFeatureAccess from the caller instead of resolving its URI.
            boolean indexed = project.getFile("src/" + path).getFullPath().toString().equals(resolved)
                    && "DynamicFeatureAccess".equals(symbol.getElementClass())
                    && savedCalls.contains(new EdtProjectAnalysisSupport.SavedCall(path, caller.line(), targetPath, name));
            if (!semantic && !indexed) {
                partial.add("qualified_call_unresolved: " + path + ":" + caller.line());
                return null;
            }
            var body = bsl.getMethodBody(new BslMethodBodyRequest(project.getName(), targetPath, name, null, 0, null));
            var first = FIRST_PARAMETER.matcher(body.getText().lines().findFirst().orElse(""));
            if (!first.find()) return null;
            String parameter = Pattern.quote(first.group(1));
            Pattern write = rule("^\\h*" + parameter + WRITE);
            Pattern reassign = rule("^\\h*" + parameter + "\\h*=");
            List<String> lines = body.getText().lines().toList();
            List<String> saved = readLines(target);
            for (int i = 0; i < lines.size(); i++) {
                String original = lineAt(saved, body.getStartLine() + i);
                if (original == null || !lines.get(i).strip().equals(original.strip())) {
                    partial.add("source_changed: " + targetPath);
                    return null;
                }
            }
            for (int i = 1; i < lines.size(); i++) {
                String text = lines.get(i);
                if (reassign.matcher(text).find()) break;
                if (!write.matcher(text).find()) continue;
                int line = body.getStartLine() + i;
                String callee = "CommonModule." + module + ".Module." + name;
                return new Fact("static_write_via_call", owner, method, callee,
                        List.of(caller, sourceLine(target, line, text)));
            }
            return null;
        } catch (EdtAstException e) {
            partial.add("qualified_call_unresolved: " + path + ":" + caller.line() + " (" + e.getCode() + ")");
            return null;
        }
    }

    private SourceLine findMembership(IFile file, String fqn) {
        Pattern member = rule("<registerRecords>\\h*" + Pattern.quote(fqn) + "\\h*</registerRecords>");
        List<String> lines = readLines(file);
        for (int i = 0; i < lines.size(); i++) {
            String text = lines.get(i);
            if (member.matcher(text).find()) return sourceLine(file, i + 1, text);
        }
        return null;
    }

    private List<String> readLines(IFile file) {
        return file.exists() ? sources.readFile(file).lines().toList() : List.of();
    }

    private static String lineAt(List<String> lines, int line) {
        return line >= 1 && line <= lines.size() ? lines.get(line - 1) : null;
    }

    private static String recorderOwner(Map<String, String> recorders, String path) {
        String[] parts = path.split("/");
        return parts.length == 3 && "Documents".equals(parts[0]) && "ObjectModule.bsl".equals(parts[2])
                ? recorders.get(parts[1]) : null;
    }

    private static SourceLine sourceLine(IFile file, int line, String text) {
        try {
            String uri = new URI("edf-source", null, file.getFullPath().toString(), "L" + line).toASCIIString();
            return new SourceLine(file.getProjectRelativePath().toPortableString(), line, text.strip(), uri);
        } catch (URISyntaxException invalid) {
            throw new IllegalArgumentException("Invalid workspace source location", invalid);
        }
    }

    private static Pattern rule(String regex) {
        return Pattern.compile(regex, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CHARACTER_CLASS);
    }

    private record MovementPatterns(Pattern direct, Pattern add, Pattern manager, Pattern query, Pattern call) {
        MovementPatterns(String register) {
            this(rule("^(?:Движения|RegisterRecords)\\h*\\.\\h*" + Pattern.quote(register) + WRITE),
                    rule("^(?:" + NAME + "\\h*=\\h*)?(?:Движения|RegisterRecords)\\h*\\.\\h*" + Pattern.quote(register)
                            + "\\h*\\.\\h*(?:Добавить|Add)\\h*\\("),
                    rule("\\b(?:РегистрыНакопления|AccumulationRegisters)\\h*\\.\\h*" + Pattern.quote(register)
                            + "\\h*\\.\\h*(?:Остатки|Обороты|ОстаткиИОбороты|Balance|Turnovers|BalanceAndTurnovers)\\h*\\("),
                    rule("^\\|?\\h*(?:(?:ИЗ|FROM|СОЕДИНЕНИЕ|JOIN)\\h+)?(?:РегистрНакопления|AccumulationRegister)\\."
                            + Pattern.quote(register) + "\\.(?:Остатки|Обороты|ОстаткиИОбороты|Balance|Turnovers|BalanceAndTurnovers)\\b"),
                    rule("^\\h*(" + NAME + ")\\h*\\.\\h*(" + NAME + ")\\h*\\(\\h*"
                            + "(?:Движения|RegisterRecords)\\h*\\.\\h*" + Pattern.quote(register) + "\\h*[,)]"));
        }

        String kind(String code, boolean recorder, boolean indexed) {
            if (recorder && direct.matcher(code).find()) return "static_write_direct";
            if (recorder && add.matcher(code).find()) return "add_to_record_set";
            if (indexed && manager.matcher(code).find()) return "semantic_read";
            if (query.matcher(code).find()) return "query_text_read";
            return "mention";
        }
    }

    private static String diagram(String register, List<Fact> facts) {
        StringBuilder text = new StringBuilder("flowchart LR\n  R[\"").append(register).append("\"]\n");
        Map<String, String> nodes = new LinkedHashMap<>();
        for (Fact fact : facts.stream().limit(PREVIEW_LIMIT).toList()) {
            boolean document = fact.owner().startsWith("Document.");
            String title = document || fact.method() == null ? fact.owner() : fact.method();
            String node = diagramNode(text, nodes, document ? fact.owner() : fact.owner() + ":" + title, title);
            if (fact.callee() != null) {
                String callee = diagramNode(text, nodes, fact.callee(), fact.callee());
                text.append("  ").append(node).append(" -->|Передача набора| ").append(callee).append('\n');
                node = callee;
            }
            text.append("  ").append(node).append(fact.kind().equals("mention") ? " -.->" : " -->")
                    .append('|').append(label(fact.kind())).append("| R\n");
        }
        return text.toString();
    }

    private static String diagramNode(StringBuilder text, Map<String, String> nodes, String identity, String title) {
        return nodes.computeIfAbsent(identity, key -> {
            String node = "N" + (nodes.size() + 1);
            text.append("  ").append(node).append("[\"").append(title.replace("\"", "#quot;"))
                    .append("\"]\n");
            return node;
        });
    }

    private static String markdown(String register, String mermaid, List<Fact> facts, Coverage coverage) {
        StringBuilder out = new StringBuilder("### Карта движений `").append(register).append("`\n\n```mermaid\n")
                .append(mermaid).append("```\n\n");
        for (Fact fact : facts.stream().limit(PREVIEW_LIMIT).toList()) {
            out.append("- ").append(label(fact.kind())).append(" · `").append(fact.owner()).append('`');
            if (fact.callee() != null) out.append(" → `").append(fact.callee()).append('`');
            for (SourceLine source : fact.evidence()) {
                out.append(" · [строка ").append(source.line()).append("](<").append(source.uri())
                        .append(">) `").append(source.file()).append('`');
            }
            out.append('\n');
        }
        if (facts.size() > PREVIEW_LIMIT) out.append("\nВ схеме ").append(PREVIEW_LIMIT).append(" из ").append(facts.size()).append(" связей.\n");
        if (!coverage.partial_reasons().isEmpty()) out.append("\nКарта частичная. Причины указаны в данных операции.\n");
        return out.append("\nДвижения в базе подтверждаются отдельным прогоном 1С.").toString();
    }

    private static String label(String kind) {
        return switch (kind) {
            case "movement_membership" -> "Регистратор";
            case "static_write_direct" -> "Флаг записи";
            case "static_write_via_call" -> "Флаг записи через общий модуль";
            case "add_to_record_set" -> "Добавление в набор";
            case "semantic_read" -> "Чтение через менеджер";
            case "query_text_read" -> "Чтение в тексте запроса";
            default -> "Упоминание";
        };
    }

    private record Location(String file, int line) {}
    private record SourceLine(String file, int line, String text, String uri) {}
    private record Fact(String kind, String owner, String method, String callee, List<SourceLine> evidence) {}
    private record Coverage(boolean indexed_bsl, boolean metadata_index, boolean truncated,
            List<String> partial_reasons, List<String> limits, boolean runtime_checked) {}
    private record Result(String project, String register, List<Fact> facts, Coverage coverage, String mermaid) {}
}

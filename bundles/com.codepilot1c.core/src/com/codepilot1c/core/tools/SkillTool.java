/*
 * Copyright (c) 2024 Example
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, version 3.
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package com.codepilot1c.core.tools;

import java.util.List;
import java.util.Map;
import java.util.ArrayList;
import com.google.gson.JsonObject;
import com.google.gson.JsonArray;
import com.google.gson.JsonParser;
import com.codepilot1c.core.skills.SkillCatalog.Material;
import java.util.concurrent.CompletableFuture;

import com.codepilot1c.core.provider.ProviderSelectionGate;
import com.codepilot1c.core.skills.SkillCatalog;
import com.codepilot1c.core.skills.SkillDefinition;

/**
 * Lists and loads lazy skill instructions.
 */
@ToolMeta(name = "skill", category = "general", tags = {"workspace"})
public final class SkillTool extends AbstractTool {

    private static final String INDEX_RESOURCE = "SKILL.md";
    private static final String SCHEMA = """
            {
              "type": "object",
              "additionalProperties": false,
              "properties": {
                "name": {
                  "type": "string",
                  "description": "Имя навыка для загрузки. Если не указано, tool возвращает список доступных skills."
                },
                "list": {
                  "type": "boolean",
                  "description": "Вернуть только список доступных навыков без body"
                },
                "resource": {
                  "type": "string",
                  "description": "Относительный Markdown-раздел навыка, например references/print-reports.md. По умолчанию SKILL.md."
                },
                "start_line": {
                  "type": "integer", "minimum": 1,
                  "description": "Первая строка раздела, начиная с 1."
                },
                "line_count": {
                  "type": "integer", "minimum": 1, "maximum": 200,
                  "description": "Число строк для адресного чтения, по умолчанию 120."
                }
              }
            }
            """; //$NON-NLS-1$

    private final SkillCatalog skillCatalog;
    private final List<Material> frozen;
    private final List<JsonObject> reads = new ArrayList<>();

    public SkillTool() {
        this(new SkillCatalog());
    }

    SkillTool(SkillCatalog skillCatalog) {
        this.skillCatalog = skillCatalog;
        this.frozen = null;
    }

    private SkillTool(List<Material> frozen) {
        this.skillCatalog = null;
        this.frozen = List.copyOf(frozen);
    }

    /** Serves only the architect-pinned immutable resource snapshot for one worker attempt. */
    public static SkillTool frozen(List<Material> materials) {
        if (materials.isEmpty()) throw new IllegalArgumentException("A frozen skill catalog requires assigned materials");
        return new SkillTool(materials);
    }

    public synchronized JsonArray readReceipts() {
        JsonArray result = new JsonArray();
        reads.forEach(read -> result.add(read.deepCopy()));
        return result;
    }

    @Override
    public String getDescription() {
        if (frozen != null) {
            return "Читает закреплённые разделы навыков. Передайте name и resource из каталога задания. "
                    + "Если раздел один, достаточно name. Если закреплён SKILL.md, он используется по умолчанию. "
                    + "Без аргументов возвращает закреплённые разделы. При продолжении используйте next_line.";
        }
        return "Загружает специализированный workflow (skill) для задачи. " //$NON-NLS-1$
                + "АВТОМАТИЧЕСКИ загружай нужный skill ДО начала работы: " //$NON-NLS-1$
                + "code review/ревью кода -> skill(name=review), " //$NON-NLS-1$
                + "рефакторинг -> skill(name=refactor), " //$NON-NLS-1$
                + "объяснение кода -> skill(name=explain), " //$NON-NLS-1$
                + "архитектура/проектирование -> skill(name=architect), " //$NON-NLS-1$
                + "валидация/аудит проекта -> skill(name=validator), " //$NON-NLS-1$
                + "проверка одного изменения в веб-клиенте -> skill(name=verify-web-client), " //$NON-NLS-1$
                + "полный E2E + UX/UI аудит новых объектов в браузере -> skill(name=web-e2e-qa). " //$NON-NLS-1$
                + "БСП -> skill(name=bsp), затем адресное чтение resource по маршрутизатору. "
                + "Выдача содержит SHA-256, источник, версию и next_line при продолжении. "
                + "Без аргументов возвращает список доступных skills."; //$NON-NLS-1$
    }

    @Override
    public String getParameterSchema() {
        if (frozen == null) return SCHEMA;
        JsonObject schema = JsonParser.parseString(SCHEMA).getAsJsonObject();
        JsonObject properties = schema.getAsJsonObject("properties");
        JsonArray names = new JsonArray();
        frozen.stream().map(Material::name).distinct().sorted().forEach(names::add);
        properties.getAsJsonObject("name").add("enum", names);
        JsonArray resources = new JsonArray();
        frozen.stream().map(Material::resource).distinct().sorted().forEach(resources::add);
        JsonObject resource = properties.getAsJsonObject("resource");
        resource.add("enum", resources);
        resource.addProperty("description", "Закреплённый раздел выбранного навыка. "
                + "При отсутствии resource читается единственный раздел навыка или закреплённый SKILL.md. "
                + "Во всех остальных случаях укажите resource явно.");
        return schema.toString();
    }

    @Override
    protected CompletableFuture<ToolResult> doExecute(ToolParameters params) {
        return readSkill(params, skillCatalog);
    }

    @Override
    protected CompletableFuture<ToolResult> doExecute(ToolParameters params, ToolExecutionContext context) {
        SkillCatalog selected = skillCatalog;
        if (frozen == null && context != null && !context.projectPath().isBlank()) {
            selected = new SkillCatalog(java.nio.file.Path.of(context.projectPath()),
                    java.nio.file.Path.of(System.getProperty("user.home")));
        }
        return readSkill(params, selected);
    }

    private Material readFrozen(String name, Map<String, Object> parameters) {
        List<Material> assigned = frozen.stream().filter(item -> name.equals(item.name())).toList();
        if (!parameters.containsKey("resource") && assigned.size() == 1) {
            return assigned.get(0);
        }
        String resource = String.valueOf(parameters.getOrDefault("resource", INDEX_RESOURCE));
        return assigned.stream().filter(item -> resource.equals(item.resource())).findFirst()
                .orElseThrow(() -> new IllegalArgumentException(parameters.containsKey("resource") || assigned.isEmpty()
                        ? "Skill resource outside the assigned snapshot"
                        : "Specify a resource from the assigned snapshot"));
    }

    private CompletableFuture<ToolResult> readSkill(ToolParameters params, SkillCatalog selectedCatalog) {
        return CompletableFuture.supplyAsync(() -> {
            Map<String, Object> parameters = params.getRaw();
            boolean backendSelectedInUi = frozen == null && org.eclipse.core.runtime.Platform.isRunning()
                    && ProviderSelectionGate.isCodePilotSelectedInUi();
            if (parameters != null && !java.util.Set.of("name", "list", "resource", "start_line", "line_count").containsAll(parameters.keySet())) {
                return ToolResult.failure("Unknown skill argument");
            }
            boolean listOnly = parameters != null && Boolean.parseBoolean(String.valueOf(parameters.get("list"))); //$NON-NLS-1$
            String name = parameters != null && parameters.get("name") != null //$NON-NLS-1$
                    ? String.valueOf(parameters.get("name")).trim() //$NON-NLS-1$
                    : ""; //$NON-NLS-1$

            if (name.isEmpty() || listOnly) {
                if (frozen != null) {
                    JsonObject result = new JsonObject();
                    JsonArray resources = new JsonArray();
                    frozen.forEach(material -> resources.add(identity(material)));
                    result.add("assigned_resources", resources);
                    return ToolResult.success(result.toString(), result);
                }
                return ToolResult.success(formatList(selectedCatalog.discoverVisibleSkills(backendSelectedInUi)));
            }

            try {
                Material material = frozen == null ? selectedCatalog.readMaterial(name,
                        String.valueOf(parameters.getOrDefault("resource", INDEX_RESOURCE)), backendSelectedInUi)
                        : readFrozen(name, parameters);
                int first = integer(parameters.getOrDefault("start_line", 1));
                int count = integer(parameters.getOrDefault("line_count", 120));
                if (first < 1 || count < 1 || count > 200) throw new IllegalArgumentException("Invalid skill line range");
                List<String> lines = material.text().lines().toList();
                if (first > Math.max(1, lines.size())) throw new IllegalArgumentException("Skill start line exceeds the resource");
                int end = (int) Math.min(lines.size(), (long) first - 1 + count);
                String text = String.join("\n", lines.subList(first - 1, end));
                JsonObject result = identity(material);
                result.addProperty("start_line", first);
                result.addProperty("end_line", end);
                result.addProperty("total_lines", lines.size());
                result.addProperty("has_more", end < lines.size());
                if (end < lines.size()) result.addProperty("next_line", end + 1);
                result.addProperty("read_bytes", text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
                result.addProperty("resource_bytes", material.text().getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
                JsonObject receipt = result.deepCopy();
                receipt.addProperty("read_at", java.time.Instant.now().toString());
                synchronized (this) { reads.add(receipt); }
                result.addProperty("text", text);
                return ToolResult.success(result.toString(), result);
            } catch (java.io.IOException | RuntimeException unavailable) {
                return ToolResult.failure("Skill read failed: " + unavailable.getMessage());
            }
        });
    }

    private static int integer(Object value) {
        return new java.math.BigDecimal(String.valueOf(value)).intValueExact();
    }

    private static JsonObject identity(Material material) {
        JsonObject result = new JsonObject();
        result.addProperty("name", material.name());
        result.addProperty("resource", material.resource());
        result.addProperty("source_type", material.sourceType());
        result.addProperty("sha256", material.sha256());
        result.add("provenance", material.provenance());
        return result;
    }

    private String formatList(List<SkillDefinition> skills) {
        if (skills.isEmpty()) {
            return "No skills available."; //$NON-NLS-1$
        }
        StringBuilder result = new StringBuilder("Available skills:\n"); //$NON-NLS-1$
        for (SkillDefinition skill : skills) {
            result.append("- ").append(skill.name()).append(": ").append(skill.description()); //$NON-NLS-1$ //$NON-NLS-2$
            if (!skill.allowedTools().isEmpty()) {
                result.append(" | allowed-tools=").append(String.join(",", skill.allowedTools())); //$NON-NLS-1$ //$NON-NLS-2$
            }
            if (skill.backendOnly()) {
                result.append(" | backend-only"); //$NON-NLS-1$
            }
            result.append('\n');
        }
        return result.toString().stripTrailing();
    }

}

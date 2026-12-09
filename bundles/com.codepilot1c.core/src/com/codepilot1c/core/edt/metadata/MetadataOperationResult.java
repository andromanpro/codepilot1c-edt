package com.codepilot1c.core.edt.metadata;

import java.util.List;

/**
 * Generic result for metadata operations.
 */
public record MetadataOperationResult(
        boolean success,
        String projectName,
        String kind,
        String name,
        String fqn,
        String message,
        List<ChildBatchItem> batchItems
) {
    public MetadataOperationResult(boolean success, String projectName, String kind, String name,
            String fqn, String message) {
        this(success, projectName, kind, name, fqn, message, List.of());
    }

    public MetadataOperationResult {
        batchItems = List.copyOf(batchItems);
    }

    public record ChildBatchItem(Integer index, String fqn, boolean created, String reason) {}

    public String formatForLlm() {
        if (success) {
            boolean partial = batchItems.stream().anyMatch(item -> !item.created());
            String summary = """
                    ✅ Операция с метаданными %s.
                    Проект: %s
                    Тип: %s
                    Имя: %s
                    FQN: %s
                    %s
                    """.formatted(
                    partial ? "выполнена частично" : "выполнена",
                    safe(projectName),
                    safe(kind),
                    safe(name),
                    safe(fqn),
                    safe(message)); //$NON-NLS-1$
            if (batchItems.isEmpty()) {
                return summary;
            }
            StringBuilder report = new StringBuilder(summary).append("Исходы элементов пакета\n");
            for (ChildBatchItem item : batchItems) {
                String target = item.fqn() == null ? "Элемент " + (item.index() + 1) : item.fqn();
                report.append("- ").append(target);
                if (item.created()) {
                    report.append(" — создан\n");
                } else {
                    report.append(" — пропущен (").append(item.reason()).append(")\n");
                }
            }
            return report.toString();
        }
        return """
                ❌ Операция с метаданными не выполнена.
                Проект: %s
                Тип: %s
                Имя: %s
                %s
                """.formatted(
                safe(projectName),
                safe(kind),
                safe(name),
                safe(message)); //$NON-NLS-1$
    }

    private String safe(String value) {
        return value == null ? "" : value; //$NON-NLS-1$
    }
}

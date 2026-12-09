package com.codepilot1c.core.edt.dcs;

/**
 * Generic DCS node projection for agent-level reasoning.
 */
public record DcsNodeItem(
        String nodeKind,
        String name,
        String details,
        DcsStandardPeriod standardPeriod,
        Layout layout
) {
    public DcsNodeItem(String nodeKind, String name, String details) {
        this(nodeKind, name, details, null, null);
    }

    public DcsNodeItem(String nodeKind, String name, String details, DcsStandardPeriod standardPeriod) {
        this(nodeKind, name, details, standardPeriod, null);
    }

    public record Layout(int index, String templateName, Boolean templatePresent, String contentType,
            String field, Group group, Group secondaryGroup) {
    }

    public record Group(String name, java.util.List<String> fields, String templateType) {
    }
}

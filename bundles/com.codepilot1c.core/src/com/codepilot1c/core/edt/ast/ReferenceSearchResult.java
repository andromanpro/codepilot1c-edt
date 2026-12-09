package com.codepilot1c.core.edt.ast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Structured references result.
 */
public class ReferenceSearchResult {

    private final String objectFqn;
    private final String engine;
    private final List<ReferenceItem> references;
    private final boolean truncated;
    private final boolean bslSearchCompleted;
    private final boolean metadataIndexAvailable;

    public ReferenceSearchResult(String objectFqn, String engine, List<ReferenceItem> references) {
        this(objectFqn, engine, references, false, true);
    }

    public ReferenceSearchResult(String objectFqn, String engine, List<ReferenceItem> references,
            boolean truncated, boolean bslSearchCompleted) {
        this(objectFqn, engine, references, truncated, bslSearchCompleted, true);
    }

    public ReferenceSearchResult(String objectFqn, String engine, List<ReferenceItem> references,
            boolean truncated, boolean bslSearchCompleted, boolean metadataIndexAvailable) {
        this.objectFqn = objectFqn;
        this.engine = engine;
        this.references = new ArrayList<>(references != null ? references : List.of());
        this.truncated = truncated;
        this.bslSearchCompleted = bslSearchCompleted;
        this.metadataIndexAvailable = metadataIndexAvailable;
    }

    public String getObjectFqn() {
        return objectFqn;
    }

    public String getEngine() {
        return engine;
    }

    public List<ReferenceItem> getReferences() {
        return Collections.unmodifiableList(references);
    }

    public boolean isTruncated() {
        return truncated;
    }

    public boolean isBslSearchCompleted() {
        return bslSearchCompleted;
    }

    public boolean isMetadataIndexAvailable() {
        return metadataIndexAvailable;
    }

    public static class ReferenceItem {
        private final String category;
        private final String path;
        private final int line;
        private final String snippet;

        public ReferenceItem(String category, String path, int line, String snippet) {
            this.category = category;
            this.path = path;
            this.line = line;
            this.snippet = snippet;
        }

        public String getCategory() {
            return category;
        }

        public String getPath() {
            return path;
        }

        public int getLine() {
            return line;
        }

        public String getSnippet() {
            return snippet;
        }
    }
}

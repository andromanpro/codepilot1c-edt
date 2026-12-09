/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.core.agent.worker;

import java.io.IOException;
import java.util.Objects;
import java.util.function.Consumer;
import com.codepilot1c.core.edt.development.SourceReceipt;
import com.google.gson.JsonObject;

/** Selects one implementation behind the existing durable worker queue. */
public final class RoutingWorkerBackend implements WorkerBackend {
    private final WorkerBackend embedded;
    private final WorkerBackend external;

    public RoutingWorkerBackend(WorkerBackend embedded, WorkerBackend external) {
        this.embedded = Objects.requireNonNull(embedded);
        this.external = Objects.requireNonNull(external);
    }

    private WorkerBackend selected(JsonObject specification) {
        return "external".equals(WorkerService.executionMode(specification)) ? external : embedded;
    }

    @Override public Run start(String jobId, JsonObject specification, Consumer<JsonObject> checkpoint) {
        return selected(specification).start(jobId, specification, checkpoint);
    }
    @Override public void verifyAcceptance(JsonObject specification, JsonObject result) throws IOException {
        selected(specification).verifyAcceptance(specification, result);
    }
    @Override public void verifyAcceptance(JsonObject specification, JsonObject result, SourceReceipt.Control control)
            throws IOException {
        selected(specification).verifyAcceptance(specification, result, control);
    }
}

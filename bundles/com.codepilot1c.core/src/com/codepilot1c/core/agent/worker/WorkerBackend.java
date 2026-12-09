/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.core.agent.worker;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import com.google.gson.JsonObject;

/** One isolated execution of the existing CodePilot agent loop. */
public interface WorkerBackend {
    Run start(String jobId, JsonObject specification, Consumer<JsonObject> checkpoint);
    default void verifyAcceptance(JsonObject specification, JsonObject result) throws java.io.IOException {
        WorkerTestEvidence.verify(specification, result);
    }
    default void verifyAcceptance(JsonObject specification, JsonObject result,
            com.codepilot1c.core.edt.development.SourceReceipt.Control control) throws java.io.IOException {
        control.check();
        verifyAcceptance(specification, result);
        control.check();
    }

    interface Run {
        /** Completes only after execution and any in-flight tool have stopped. */
        CompletableFuture<JsonObject> result();
        /** Requests cancellation. The caller waits for result() or quarantines an unconfirmed stop. */
        void cancel();
        /** A read-only snapshot of work actually observed by this backend. */
        default Activity activity() {
            return new Activity(Phase.UNKNOWN, List.of());
        }
        default Observation observation() {
            return new Observation(activity(), null);
        }
    }

    enum Phase {
        PREPARING, WAITING_FOR_MODEL, RUNNING_TOOL, WAITING_FOR_CONTROLLER, BETWEEN_CALLS, FINISHING, UNKNOWN
    }

    record Activity(Phase phase, List<String> tools) {
        public Activity {
            tools = List.copyOf(tools);
        }
    }

    /** Activity and any live accounting sampled from the same backend state. */
    record Observation(Activity activity, JsonObject metrics) { }
}

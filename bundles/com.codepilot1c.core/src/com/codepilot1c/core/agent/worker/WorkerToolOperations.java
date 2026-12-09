// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.agent.worker;

import java.nio.file.Path;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** Tracks actual in-process completion while a cancelled model future can already be terminal. */
final class WorkerToolOperations {
    private static final ConcurrentMap<Path, AtomicInteger> ACTIVE = new ConcurrentHashMap<>();
    private static final Object COMPLETIONS = new Object();

    private WorkerToolOperations() { }

    static Lease begin(Path project) {
        Path root = project.toAbsolutePath().normalize();
        ACTIVE.compute(root, (key, count) -> {
            if (count == null) return new AtomicInteger(1);
            count.incrementAndGet();
            return count;
        });
        return new Lease(root);
    }

    static int pending(Path project) {
        AtomicInteger count = ACTIVE.get(project.toAbsolutePath().normalize());
        return count == null ? 0 : count.get();
    }

    static int pendingBelow(Path root) {
        Path boundary = root.toAbsolutePath().normalize();
        return ACTIVE.entrySet().stream().filter(entry -> entry.getKey().startsWith(boundary))
                .mapToInt(entry -> entry.getValue().get()).sum();
    }

    static void requireIdleBelow(Path root) {
        if (pendingBelow(root) > 0) throw new IllegalStateException("A worker tool operation is still running; state verification requires its actual completion");
    }

    static void awaitIdleBelow(Path root) throws InterruptedException {
        synchronized (COMPLETIONS) {
            while (pendingBelow(root) > 0) COMPLETIONS.wait();
        }
    }

    static final class Lease implements AutoCloseable {
        private final Path project;
        private final AtomicBoolean closed = new AtomicBoolean();

        private Lease(Path project) { this.project = project; }

        @Override public void close() {
            if (!closed.compareAndSet(false, true)) return;
            synchronized (COMPLETIONS) {
                ACTIVE.computeIfPresent(project, (key, count) -> count.decrementAndGet() == 0 ? null : count);
                COMPLETIONS.notifyAll();
            }
        }
    }
}

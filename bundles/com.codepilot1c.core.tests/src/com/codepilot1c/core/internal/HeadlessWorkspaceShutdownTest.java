// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.internal;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.IJobManager;
import org.eclipse.core.runtime.jobs.Job;
import org.junit.After;
import org.junit.Test;

public class HeadlessWorkspaceShutdownTest {

    private static final String SYNC_JOB_CLASS = SynchronizationJob.class.getName();
    private static final long WAIT_NANOS = TimeUnit.SECONDS.toNanos(10);

    private final List<Job> scheduled = new ArrayList<>();

    @After
    public void cancelScheduledJobs() {
        scheduled.forEach(Job::cancel);
    }

    @Test
    public void drainsActiveSyncJobsAndSkipsCurrentAndUnrelatedJobs() throws Exception {
        Job unrelated = schedule(Job.create("unrelated", monitor -> { }));
        Job inactive = new SynchronizationJob();
        Job current = schedule(new SynchronizationJob());
        Job first = schedule(new SynchronizationJob());
        Job next = schedule(new SynchronizationJob());
        CountDownLatch firstSnapshot = new CountDownLatch(1);
        CountDownLatch nextSnapshot = new CountDownLatch(1);
        AtomicInteger polls = new AtomicInteger();
        IJobManager manager = jobManager(current, () -> {
            if (polls.incrementAndGet() == 1) {
                firstSnapshot.countDown();
                return new Job[] {unrelated, inactive, current, first};
            }
            nextSnapshot.countDown();
            return new Job[] {unrelated, inactive, current, first, next};
        });
        FutureTask<Void> wait = new FutureTask<>(() -> awaitJobs(manager, WAIT_NANOS), null);
        Thread waiter = new Thread(wait, "headless EDT shutdown test");
        waiter.start();
        try {
            awaitJoin(waiter, firstSnapshot);
            first.cancel();
            awaitJoin(waiter, nextSnapshot);
            next.cancel();
            wait.get(3, TimeUnit.SECONDS);
            assertEquals(3, polls.get());
            assertEquals(Job.SLEEPING, unrelated.getState());
            assertEquals(Job.SLEEPING, current.getState());
        } finally {
            waiter.interrupt();
            waiter.join();
        }
    }

    @Test(timeout = 3000)
    public void returnsWithPendingJobWhenJoinTimesOut() {
        Job pending = schedule(new SynchronizationJob());
        awaitJobs(jobManager(null, () -> new Job[] {pending}), TimeUnit.MILLISECONDS.toNanos(50));
        assertEquals(Job.SLEEPING, pending.getState());
    }

    @Test(timeout = 3000)
    public void skipsJoinWhenBudgetHasElapsed() {
        Job pending = schedule(new SynchronizationJob());
        awaitJobs(jobManager(null, () -> new Job[] {pending}), 0);
        assertEquals(Job.SLEEPING, pending.getState());
    }

    @Test
    public void keepsInterruptStatusWhenWaitingForSynchronizationIsInterrupted() throws Exception {
        Job pending = schedule(new SynchronizationJob());
        CountDownLatch snapshot = new CountDownLatch(1);
        IJobManager manager = jobManager(null, () -> {
            snapshot.countDown();
            return new Job[] {pending};
        });
        FutureTask<Boolean> wait = new FutureTask<>(() -> {
            awaitJobs(manager, WAIT_NANOS);
            return Thread.currentThread().isInterrupted();
        });
        Thread waiter = new Thread(wait, "interrupted EDT shutdown test");
        waiter.start();
        try {
            awaitJoin(waiter, snapshot);
            waiter.interrupt();
            assertTrue(wait.get(3, TimeUnit.SECONDS));
            assertEquals(Job.SLEEPING, pending.getState());
        } finally {
            waiter.interrupt();
            waiter.join();
        }
    }

    private static void awaitJobs(IJobManager manager, long waitNanos) {
        HeadlessWorkspaceShutdown.awaitSynchronizationJobs(manager, SYNC_JOB_CLASS, waitNanos);
    }

    private static void awaitJoin(Thread waiter, CountDownLatch snapshot) throws InterruptedException {
        assertTrue("EDT did not inspect the current jobs", snapshot.await(3, TimeUnit.SECONDS));
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (waiter.getState() != Thread.State.TIMED_WAITING && waiter.isAlive()
                && System.nanoTime() < deadline) {
            Thread.sleep(1);
        }
        assertEquals(Thread.State.TIMED_WAITING, waiter.getState());
    }

    private Job schedule(Job job) {
        scheduled.add(job);
        job.schedule(TimeUnit.MINUTES.toMillis(1));
        return job;
    }

    private static IJobManager jobManager(Job current, java.util.function.Supplier<Job[]> snapshot) {
        return (IJobManager) Proxy.newProxyInstance(IJobManager.class.getClassLoader(),
                new Class<?>[] {IJobManager.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "find" -> snapshot.get();
                    case "currentJob" -> current;
                    default -> throw new AssertionError(method);
                });
    }

    private static final class SynchronizationJob extends Job {
        SynchronizationJob() {
            super("infobase synchronization test job");
        }

        @Override
        protected IStatus run(IProgressMonitor monitor) {
            return Status.OK_STATUS;
        }
    }
}

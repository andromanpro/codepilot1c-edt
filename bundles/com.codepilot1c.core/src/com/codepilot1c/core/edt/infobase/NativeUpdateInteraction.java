// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.edt.infobase;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import org.eclipse.swt.SWT;
import org.eclipse.swt.SWTException;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Listener;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.PlatformUI;
import org.osgi.framework.FrameworkUtil;

import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com.codepilot1c.core.edt.development.TaskSessionService;
import com.codepilot1c.core.tools.workspace.BackgroundJobRegistry;
import com.codepilot1c.core.tools.workspace.BackgroundJobRegistry.ProgressContext;
import com.codepilot1c.runtime.agent.CancellationToken;

/** Correlates the EDT exclusive-access question with the direct delivery that opened it. */
public final class NativeUpdateInteraction implements AutoCloseable {
    private static final String JOB_KIND = "edt_update_infobase";
    private static final String DIALOG =
            "com._1c.g5.v8.dt.internal.platform.services.ui.infobases.sync.InfobaseSynchonizationQuestionDialog";
    private static final Set<String> CANCEL = Set.of("cancel", "отмена", "отменить");
    private static final Set<String> RETRY = Set.of("retry", "повторить");
    private static final Set<String> DYNAMIC = Set.of("update dynamically", "обновить динамически");
    private static final Map<String, NativeUpdateInteraction> ACTIVE = new ConcurrentHashMap<>();
    private static final AutoCloseable UNOBSERVED = () -> {};

    private final ProgressContext job;
    private final String updateId;
    private final String project;
    private final String baseUuid;
    private final Display display;
    private final Thread owner = Thread.currentThread();
    private final Listener filter = this::shellShown;
    private volatile Map<String, Object> progress;
    private Shell pending;
    private String questionHash;
    private Map<String, Object> lastAnswer = Map.of();
    private int questionNumber;
    private boolean cancelInProgress;

    private NativeUpdateInteraction(ProgressContext job, String project, String baseUuid, Display display) {
        this.job = job;
        this.updateId = "upd-" + job.jobId();
        this.project = project;
        this.baseUuid = baseUuid;
        this.display = display;
        if (ACTIVE.putIfAbsent(updateId, this) != null) {
            throw new IllegalStateException("A native interaction already belongs to this update job");
        }
        publish("native_update_running", false);
    }

    public static AutoCloseable observe(String project, InfobaseReference base) {
        ProgressContext job = BackgroundJobRegistry.currentProgress(JOB_KIND);
        if (job == null || project == null || base == null || base.getUuid() == null
                || FrameworkUtil.getBundle(NativeUpdateInteraction.class) == null
                || !PlatformUI.isWorkbenchRunning()) {
            return UNOBSERVED;
        }
        Display display = PlatformUI.getWorkbench().getDisplay();
        if (display.isDisposed() || Display.getCurrent() == display) {
            return UNOBSERVED;
        }
        NativeUpdateInteraction interaction =
                new NativeUpdateInteraction(job, project, base.getUuid().toString(), display);
        try {
            display.syncExec(() -> display.addFilter(SWT.Show, interaction.filter));
            return interaction;
        } catch (RuntimeException failure) {
            ACTIVE.remove(interaction.updateId, interaction);
            interaction.publish("native_question_monitor_unavailable", true);
            throw failure;
        }
    }

    public static List<Map<String, Object>> list(String project) {
        BackgroundJobRegistry jobs = BackgroundJobRegistry.getInstance();
        return jobs.listJobs(JOB_KIND).stream().map(jobs::getProgress)
                .filter(entry -> project.equals(entry.get("project")) && entry.containsKey("update_id"))
                .toList();
    }

    public static Map<String, Object> status(String updateId) {
        Map<String, Object> receipt = BackgroundJobRegistry.getInstance().getProgress(jobId(updateId));
        if (!updateId.equals(receipt.get("update_id"))) {
            throw new IllegalArgumentException("The original update scope is unavailable");
        }
        return receipt;
    }

    public static Map<String, Object> cancel(String updateId, String expectedHash, CancellationToken cancellation) {
        jobId(updateId);
        NativeUpdateInteraction interaction = ACTIVE.get(updateId);
        if (interaction == null || interaction.display.isDisposed()) {
            throw new IllegalStateException("The original native question is no longer active");
        }
        AtomicReference<RuntimeException> failure = new AtomicReference<>();
        interaction.display.syncExec(() -> {
            try {
                interaction.cancelQuestion(expectedHash, cancellation);
            } catch (RuntimeException error) {
                // The workbench's event loop can log an exception without returning it to the caller.
                failure.set(error);
            }
        });
        if (failure.get() != null) {
            throw failure.get();
        }
        return interaction.progress;
    }

    private static String jobId(String updateId) {
        if (!updateId.matches("upd-[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}")) {
            throw new IllegalArgumentException("Expected an update ID returned by this EDT");
        }
        return updateId.substring(4);
    }

    private void shellShown(Event event) {
        if (display.getSyncThread() != owner || !(event.widget instanceof Shell shell)) {
            return;
        }
        try {
            Question question = inspect(shell);
            if (question != null) {
                pending = shell;
                questionNumber++;
                questionHash = fingerprint(question);
                publish("waiting_for_exclusive_access", false);
            }
        } catch (SWTException ignored) {
            // A transient or closing shell cannot become an actionable question.
        }
    }

    private void cancelQuestion(String expectedHash, CancellationToken cancellation) {
        Shell answered = pending;
        Question question = inspect(answered);
        if (cancelInProgress || ACTIVE.get(updateId) != this || question == null || !answered.isVisible()
                || !expectedHash.equals(questionHash)
                || !expectedHash.equals(fingerprint(question)) || !question.cancel().isEnabled()) {
            throw new IllegalStateException("Stale, unowned or currently answering native update question");
        }
        cancelInProgress = true;
        try {
            dispatchCancel(cancellation, () -> question.cancel().notifyListeners(SWT.Selection, new Event()),
                    () -> ownedQuestionStillOpen(answered),
                    outcome -> recordCancelOutcome(answered, expectedHash, outcome));
        } finally {
            cancelInProgress = false;
        }
    }

    static void dispatchCancel(CancellationToken cancellation, Runnable dispatch, BooleanSupplier stillOpen,
            Consumer<CancelOutcome> record) {
        // Runs on the SWT thread. A queued call may have expired while waiting for that thread.
        if (cancellation.isCancelled()) {
            throw new IllegalStateException("Update cancel request expired before dispatch");
        }
        try {
            dispatch.run();
        } catch (RuntimeException error) {
            record.accept(stillOpen.getAsBoolean() ? CancelOutcome.QUESTION_RETAINED : CancelOutcome.UNKNOWN);
            throw error;
        }
        if (stillOpen.getAsBoolean()) {
            record.accept(CancelOutcome.QUESTION_RETAINED);
            throw new IllegalStateException("Native question remains open after cancel dispatch");
        }
        record.accept(CancelOutcome.REQUESTED);
    }

    private boolean ownedQuestionStillOpen(Shell answered) {
        if (pending != answered) {
            return false;
        }
        try {
            Question current = inspect(answered);
            return current != null && answered.isVisible();
        } catch (SWTException ignored) {
            return false;
        }
    }

    private void recordCancelOutcome(Shell answered, String expectedHash, CancelOutcome outcome) {
        if (ACTIVE.get(updateId) != this) {
            return;
        }
        if (outcome == CancelOutcome.QUESTION_RETAINED && pending == answered) {
            Question current = inspect(answered);
            if (current != null && !fingerprint(current).equals(questionHash)) {
                questionNumber++;
                questionHash = fingerprint(current);
            }
            publish("cancel_failed_question_retained", false);
            return;
        }
        if (outcome == CancelOutcome.REQUESTED) {
            lastAnswer = Map.of("action", "cancel", "question_sha256", expectedHash);
        }
        if (pending == answered && expectedHash.equals(questionHash)) {
            pending = null;
            questionHash = null;
        }
        publish(questionHash != null ? "waiting_for_exclusive_access"
                : outcome == CancelOutcome.REQUESTED ? "cancel_requested" : "cancel_outcome_unknown", false);
    }

    enum CancelOutcome { REQUESTED, QUESTION_RETAINED, UNKNOWN }

    private record Question(Button cancel, String message, List<Map<String, Object>> choices) {}

    private static Question inspect(Shell shell) {
        if (shell == null || shell.isDisposed() || shell.getData() == null
                || !DIALOG.equals(shell.getData().getClass().getName())) {
            return null;
        }
        List<Control> controls = new ArrayList<>();
        collectControls(shell, controls);
        String message = controls.stream().filter(Label.class::isInstance).map(Label.class::cast)
                .map(Label::getText).reduce((first, next) -> first + "\n" + next).orElse("");
        List<Button> buttons = controls.stream().filter(Button.class::isInstance).map(Button.class::cast).toList();
        String description = message.toLowerCase(Locale.ROOT);
        if (buttons.size() < 2 || buttons.size() > 3
                || !(description.contains("exclusive lock") || description.contains("исключительной блокировки")
                        || description.contains("монопольного доступа"))) {
            return null;
        }
        int retryCount = 0;
        Button cancel = null;
        List<Map<String, Object>> choices = new ArrayList<>();
        for (Button button : buttons) {
            if (!(button.getData() instanceof Integer nativeButtonId)) {
                return null;
            }
            String label = button.getText().replace("&", "").strip().toLowerCase(Locale.ROOT);
            if (CANCEL.contains(label)) {
                if (cancel != null) {
                    return null;
                }
                cancel = button;
            } else if (RETRY.contains(label)) {
                retryCount++;
            } else if (!DYNAMIC.contains(label)) {
                return null;
            }
            choices.add(Map.of("native_id", nativeButtonId, "label", label, "enabled", button.isEnabled()));
        }
        return retryCount == 1 && cancel != null ? new Question(cancel, message, choices) : null;
    }

    private static void collectControls(Composite container, List<Control> items) {
        for (Control control : container.getChildren()) {
            items.add(control);
            if (control instanceof Composite nested) {
                collectControls(nested, items);
            }
        }
    }

    private String fingerprint(Question question) {
        return TaskSessionService.fingerprint(List.of(updateId, baseUuid, questionNumber,
                InfobasePaths.hash(question.message()), question.choices()));
    }

    private void publish(String stage, boolean terminal) {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("job_id", job.jobId());
        snapshot.put("update_id", updateId);
        snapshot.put("project", project);
        snapshot.put("base_uuid", baseUuid);
        snapshot.put("stage", stage);
        snapshot.put("terminal", terminal);
        snapshot.put("new_update_dispatched", false);
        snapshot.put("last_answer", lastAnswer);
        if (questionHash != null) {
            snapshot.put("pending_question_sha256", questionHash);
            snapshot.put("question_kind", "exclusive_access");
            snapshot.put("allowed_actions", List.of("cancel"));
        }
        progress = Map.copyOf(snapshot);
        job.publish().accept(progress);
    }

    @Override
    public void close() {
        ACTIVE.remove(updateId, this);
        if (!display.isDisposed()) {
            display.syncExec(() -> display.removeFilter(SWT.Show, filter));
        }
        pending = null;
        questionHash = null;
        publish("native_update_returned", true);
    }
}

// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.ui.views;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.jface.dialogs.Dialog;
import org.eclipse.jface.dialogs.IDialogConstants;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.TabFolder;
import org.eclipse.swt.widgets.TabItem;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.ide.IDE;

import com.codepilot1c.core.diff.LineDiffUtils;
import com.codepilot1c.core.session.AgentReviewJournal;
import com.codepilot1c.core.session.AgentReviewJournal.Entry;
import com.codepilot1c.core.session.AgentReviewJournal.RequestContext;
import com.codepilot1c.core.session.AgentReviewJournal.WorkerTask;
import com.codepilot1c.core.session.AgentSourceChange;
import com.codepilot1c.core.tools.AgentWorkerTool;

/** Local history of completed writes and pending architect questions for a selected task. */
final class ChatReviewDialog extends Dialog {
    private record Task(String label, List<Entry> changes, WorkerTask worker, RequestContext request) { }

    record ReviewData(List<Task> tasks, String workerError, boolean requestHistoryUnavailable) { }

    private final ReviewData data;
    private final IWorkbenchPage page;
    private Combo taskSelector;
    private org.eclipse.swt.widgets.List files;
    private StyledText diff;
    private StyledText question;
    private StyledText requestContext;
    private TabFolder tabs;
    private Button openFile;
    private Button openQuestion;

    ChatReviewDialog(Shell shell, IWorkbenchPage page, ReviewData data) {
        super(shell);
        setShellStyle(getShellStyle() | SWT.RESIZE);
        this.page = page;
        this.data = data;
    }

    static ReviewData load(String sessionId, String projectPath) throws IOException {
        var journal = AgentReviewJournal.currentWorkspace();
        var all = new ArrayList<Task>();
        var byTurn = new LinkedHashMap<String, List<Entry>>();
        String owner = "chat-" + sessionId;
        for (Entry entry : journal.read(owner)) {
            byTurn.computeIfAbsent(entry.task(), ignored -> new ArrayList<>()).add(entry);
        }
        boolean requestHistoryUnavailable = false;
        try {
            for (RequestContext request : journal.readRequests(owner)) {
                var entries = byTurn.remove(request.task());
                all.add(new Task("Ход чата " + shortId(request.task()), entries == null ? List.of() : List.copyOf(entries),
                        null, request));
            }
        } catch (IOException | RuntimeException unavailable) {
            requestHistoryUnavailable = true;
        }
        byTurn.forEach((turn, entries) -> all.add(new Task("Ход чата " + shortId(turn), List.copyOf(entries), null, null)));
        String workerError = null;
        if (projectPath != null && !projectPath.isBlank()) {
            try {
                var workerJobs = new ArrayList<>(AgentWorkerTool.reviewJobs(Path.of(projectPath)));
                java.util.Collections.reverse(workerJobs);
                for (WorkerTask job : workerJobs) {
                    all.add(new Task(job.request() + " · " + job.status(), journal.read("worker-" + job.id()), job, null));
                }
            } catch (IOException | RuntimeException unavailable) {
                workerError = "Журнал задач воркера временно недоступен.";
            }
        }
        return new ReviewData(List.copyOf(all), workerError, requestHistoryUnavailable);
    }

    @Override protected void configureShell(Shell shell) {
        super.configureShell(shell);
        shell.setText("Правки агента");
    }

    @Override protected Point getInitialSize() {
        return new Point(920, 650);
    }

    @Override protected Control createDialogArea(Composite parent) {
        Composite content = (Composite) super.createDialogArea(parent);
        Composite selection = new Composite(content, SWT.NONE);
        selection.setLayout(new GridLayout(3, false));
        selection.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));
        new Label(selection, SWT.NONE).setText("Задание");
        taskSelector = new Combo(selection, SWT.DROP_DOWN | SWT.READ_ONLY);
        taskSelector.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        taskSelector.setItems(data.tasks().stream().map(Task::label).toArray(String[]::new));
        taskSelector.addListener(SWT.Selection, event -> selectTask());
        openQuestion = new Button(selection, SWT.PUSH);
        openQuestion.setText("Вопрос архитектору");
        openQuestion.addListener(SWT.Selection, event -> tabs.setSelection(1));

        tabs = new TabFolder(content, SWT.NONE);
        tabs.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
        TabItem changesTab = new TabItem(tabs, SWT.NONE);
        changesTab.setText("Изменения");
        Composite changes = new Composite(tabs, SWT.NONE);
        changes.setLayout(new GridLayout(2, false));
        files = new org.eclipse.swt.widgets.List(changes, SWT.SINGLE | SWT.BORDER | SWT.V_SCROLL | SWT.H_SCROLL);
        var fileLayout = new GridData(SWT.FILL, SWT.FILL, false, true);
        fileLayout.widthHint = 290;
        files.setLayoutData(fileLayout);
        files.addListener(SWT.Selection, event -> selectChange());
        diff = new StyledText(changes, SWT.BORDER | SWT.READ_ONLY | SWT.MULTI | SWT.V_SCROLL | SWT.H_SCROLL);
        diff.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
        openFile = new Button(changes, SWT.PUSH);
        openFile.setText("Открыть в EDT");
        openFile.addListener(SWT.Selection, event -> openSelection());
        changesTab.setControl(changes);

        TabItem questionTab = new TabItem(tabs, SWT.NONE);
        questionTab.setText("Вопрос архитектору");
        question = new StyledText(tabs, SWT.BORDER | SWT.READ_ONLY | SWT.MULTI | SWT.V_SCROLL | SWT.WRAP);
        questionTab.setControl(question);
        TabItem contextTab = new TabItem(tabs, SWT.NONE);
        contextTab.setText("Контекст первого запроса");
        requestContext = new StyledText(tabs, SWT.BORDER | SWT.READ_ONLY | SWT.MULTI | SWT.V_SCROLL | SWT.WRAP);
        contextTab.setControl(requestContext);
        if (data.workerError() != null) {
            new Label(content, SWT.WRAP).setText(data.workerError());
        }
        if (!data.tasks().isEmpty()) {
            taskSelector.select(data.tasks().size() - 1);
        }
        selectTask();
        return content;
    }

    @Override protected void createButtonsForButtonBar(Composite parent) {
        createButton(parent, IDialogConstants.OK_ID, "Закрыть", true);
    }

    private Task selectedTask() {
        int index = taskSelector.getSelectionIndex();
        return index < 0 ? null : data.tasks().get(index);
    }

    private void selectTask() {
        Task task = selectedTask();
        files.removeAll();
        WorkerTask worker = task == null ? null : task.worker();
        if (task != null) {
            for (Entry entry : task.changes()) {
                files.add(entry.change().project() + " / " + entry.change().path() + " · " + entry.tool());
            }
            if (!task.changes().isEmpty()) {
                files.select(0);
            }
        }
        boolean waiting = worker != null && worker.questionId() != null;
        openQuestion.setEnabled(waiting);
        question.setText(waiting ? "Задание " + worker.id() + "\nВопрос " + worker.questionId()
                + "\n\n" + worker.question() + "\n\nОснование\n" + worker.evidence()
                + "\n\nВлияние\n" + worker.impact() + "\n\nВарианты\n" + worker.options()
                : "Открытых вопросов по этому заданию нет.");
        requestContext.setText(task != null && task.request() != null ? formatRequest(task.request())
                : data.requestHistoryUnavailable() ? "Журнал запросов недоступен."
                : "Для этого хода сведения о первом запросе отсутствуют.");
        selectChange();
    }

    private static String formatRequest(RequestContext request) {
        String model = request.model().isBlank() ? "Модель из настроек провайдера" : request.model();
        String tools = String.join(", ", request.tools());
        return "Состав запроса при передаче из чата провайдеру\n" + request.at()
                + "\n\nПроект  " + request.project() + "\nПрофиль  " + request.profile()
                + "\nПровайдер  " + request.provider() + "\nМодель  " + model
                + "\n\nСистемное сообщение, символов  " + request.systemCharacters()
                + "\nСообщения по ролям  " + request.messages() + "\nВложения по типам  " + request.attachments()
                + "\n\nИнструкции\n" + String.join("\n", request.instructions())
                + "\n\nПодключённые навыки\n" + String.join(", ", request.skills())
                + "\n\nДоступные инструменты  " + request.toolCount() + "\n" + tools
                + (request.toolCount() > request.tools().size() ? "\nПоказаны первые " + request.tools().size() : "");
    }

    private AgentSourceChange selectedChange() {
        Task task = selectedTask();
        int index = files.getSelectionIndex();
        return task == null || index < 0 ? null : task.changes().get(index).change();
    }

    private void selectChange() {
        AgentSourceChange change = selectedChange();
        openFile.setEnabled(change != null);
        diff.setText(change == null ? "Подтверждённых правок в этом задании пока нет." : formatDiff(change));
    }

    static String formatDiff(AgentSourceChange change) {
        String original = change.before() == null ? "" : change.before();
        String updated = change.after() == null ? "" : change.after();
        var result = new StringBuilder(change.excerpt() ? "Фрагмент изменения\n\n" : "");
        if (original.chars().filter(ch -> ch == '\n').count() > 1500
                || updated.chars().filter(ch -> ch == '\n').count() > 1500) {
            return result.append("До\n").append(original).append("\n\nПосле\n").append(updated).toString();
        }
        for (var row : LineDiffUtils.computeDiff(original, updated).getAllLines()) {
            String prefix = switch (row.getType()) {
                case ADDED -> "+ ";
                case DELETED -> "- ";
                default -> "  ";
            };
            result.append(prefix).append(row.getContent()).append('\n');
        }
        return result.toString();
    }

    private void openSelection() {
        AgentSourceChange change = selectedChange();
        if (change == null) {
            return;
        }
        try {
            var project = ResourcesPlugin.getWorkspace().getRoot().getProject(change.project());
            var relative = org.eclipse.core.runtime.Path.fromPortableString(change.path());
            if (!project.isOpen() || project.getLocationURI() == null
                    || !project.getLocationURI().toString().equals(change.projectLocation())
                    || relative.isAbsolute() || relative.getDevice() != null
                    || !relative.toPortableString().equals(change.path())
                    || relative.segmentCount() == 0 || relative.toPortableString().contains("../")) {
                throw new IllegalStateException("Проект или расположение файла изменились.");
            }
            var file = project.getFile(relative);
            if (!file.exists() || file.isLinked(IResource.CHECK_ANCESTORS)) {
                throw new IllegalStateException("Файл недоступен в исходном проекте.");
            }
            IDE.openEditor(page, file);
            close();
        } catch (Exception failure) {
            MessageDialog.openWarning(getShell(), "Правки агента", failure.getMessage());
        }
    }

    private static String shortId(String id) {
        return id.substring(0, Math.min(id.length(), 8));
    }
}

/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.ui.handlers;

import java.util.concurrent.CompletableFuture;

import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.core.resources.IFile;
import org.eclipse.jface.dialogs.IDialogConstants;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.dialogs.TitleAreaDialog;
import org.eclipse.jface.layout.GridDataFactory;
import org.eclipse.jface.text.ITextSelection;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.program.Program;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Link;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Text;
import org.eclipse.ui.handlers.HandlerUtil;
import org.eclipse.ui.texteditor.ITextEditor;

import com.codepilot1c.core.tools.git.GitInspectTool;
import com.google.gson.JsonObject;

/** Displays the Git origin of the line selected in the BSL editor and its verified delivery links. */
public final class LineHistoryHandler extends AbstractHandler {
    private static final String TITLE = "История строки BSL";

    @Override
    public Object execute(ExecutionEvent event) {
        Shell shell = HandlerUtil.getActiveShell(event);
        if (shell == null || shell.isDisposed()) return null;
        var active = HandlerUtil.getActiveEditor(event);
        ITextEditor editor = active instanceof ITextEditor text ? text
                : active == null ? null : active.getAdapter(ITextEditor.class);
        if (editor == null || editor.getEditorInput() == null || editor.getSelectionProvider() == null
                || !(editor.getSelectionProvider().getSelection() instanceof ITextSelection selection)) {
            MessageDialog.openInformation(shell, TITLE, "Поставьте курсор на строку открытого модуля BSL.");
            return null;
        }
        IFile file = editor.getEditorInput().getAdapter(IFile.class);
        var document = editor.getDocumentProvider().getDocument(editor.getEditorInput());
        if (file == null || document == null || !"bsl".equalsIgnoreCase(file.getFileExtension())) {
            MessageDialog.openInformation(shell, TITLE, "Откройте модуль BSL в проекте EDT.");
            return null;
        }
        String path = file.getProjectRelativePath().toPortableString();
        String project = file.getProject().getName();
        String text = document.get();
        int line = selection.getStartLine() + 1;
        var display = shell.getDisplay();
        CompletableFuture.supplyAsync(() -> GitInspectTool.inspectSelectedLine(project, path, line, text))
                .whenComplete((result, error) -> {
            if (display.isDisposed()) return;
            display.asyncExec(() -> {
                if (shell.isDisposed()) return;
                if (error == null) {
                    show(shell, result);
                } else {
                    Throwable cause = error.getCause() == null ? error : error.getCause();
                    MessageDialog.openInformation(shell, TITLE, cause.getMessage());
                }
            });
        });
        return null;
    }

    private static void show(Shell parent, JsonObject result) {
        new TitleAreaDialog(parent) {
            @Override
            protected void configureShell(Shell shell) {
                super.configureShell(shell);
                shell.setText(TITLE);
            }

            @Override
            protected Control createDialogArea(Composite parent) {
                Composite area = (Composite) super.createDialogArea(parent);
                setTitle(TITLE);
                setMessage(result.get("file_path").getAsString() + " · строка " + result.get("line").getAsInt());
                Composite content = new Composite(area, SWT.NONE);
                content.setLayout(new GridLayout(1, false));
                GridDataFactory.fillDefaults().grab(true, false).applyTo(content);

                JsonObject origin = result.getAsJsonObject("origin");
                field(content, "Коммит происхождения", origin.get("commit").getAsString());
                var deliveries = result.getAsJsonArray("deliveries");
                if (deliveries.isEmpty()) {
                    new Label(content, SWT.NONE).setText("В сохранённой истории проекта для коммита есть только сведения Git.");
                } else {
                    for (int i = 0; i < Math.min(deliveries.size(), 4); i++) {
                        JsonObject delivery = deliveries.get(i).getAsJsonObject();
                        link(content, "Открыть коммит", delivery.get("commit_url").getAsString());
                        link(content, "Открыть задачу " + delivery.get("jira_key").getAsString(),
                                delivery.get("jira_url").getAsString());
                        field(content, "Задание EDT", delivery.get("job_id").getAsString());
                        field(content, "SHA-256 квитанции поставки", delivery.get("delivery_sha256").getAsString());
                        new Label(content, SWT.NONE).setText(delivery.get("source_confirmed").getAsBoolean()
                                ? "Версия исходника подтверждена приёмкой EDT."
                                : "Подтверждена поставка коммита. Версия исходника требует сверки.");
                    }
                    if (deliveries.size() > 4) {
                        new Label(content, SWT.NONE).setText("Показаны 4 из " + deliveries.size() + " квитанций.");
                    }
                }
                return area;
            }

            @Override
            protected void createButtonsForButtonBar(Composite parent) {
                createButton(parent, IDialogConstants.OK_ID, "Закрыть", true);
            }
        }.open();
    }

    private static void field(Composite parent, String label, String value) {
        new Label(parent, SWT.NONE).setText(label);
        Text field = new Text(parent, SWT.READ_ONLY | SWT.BORDER);
        GridDataFactory.fillDefaults().grab(true, false).hint(470, SWT.DEFAULT).applyTo(field);
        field.setText(value);
    }

    private static void link(Composite parent, String label, String url) {
        Link link = new Link(parent, SWT.NONE);
        link.setText("<a>" + label + "</a>");
        link.addListener(SWT.Selection, event -> Program.launch(url));
    }
}

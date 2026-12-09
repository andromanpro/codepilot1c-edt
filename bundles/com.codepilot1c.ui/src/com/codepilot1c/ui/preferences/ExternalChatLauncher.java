package com.codepilot1c.ui.preferences;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.eclipse.core.resources.IProject;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.FileDialog;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.tm.terminal.view.core.interfaces.constants.ITerminalsConnectorConstants;
import org.eclipse.tm.terminal.view.ui.launcher.LauncherDelegateManager;

public final class ExternalChatLauncher {
    private ExternalChatLauncher() {}

    public static List<String> profiles() {
        String home = System.getenv("DSH_HOME");
        Path root = (home == null || home.isBlank() ? Path.of(System.getProperty("user.home"),".dsh") : Path.of(home)).resolve("profiles");
        if (!Files.isDirectory(root)) return List.of();
        try (var dirs = Files.list(root)) {
            return dirs.filter(ExternalChatLauncher::isHeadlessProfile)
                    .map(p -> p.getFileName().toString()).filter(n -> n.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,95}"))
                    .sorted().toList();
        } catch (IOException e) {return List.of();}
    }

    private static boolean isHeadlessProfile(Path directory) {
        Path manifest = directory.resolve("package.json");
        try {
            if (!Files.isRegularFile(manifest) || Files.size(manifest) > 1024 * 1024) return false;
            try (var reader = Files.newBufferedReader(manifest)) {
                var root = com.google.gson.JsonParser.parseReader(reader).getAsJsonObject();
                if (!root.has("dsh")) return false;
                var profile = root.getAsJsonObject("dsh").getAsJsonObject("profile");
                if (profile == null || !profile.has("bundles")) return false;
                for (var item : profile.getAsJsonArray("bundles"))
                    if (item.isJsonPrimitive() && "@deepseek-ai/dsh-headless".equals(item.getAsString())) return true;
            }
        } catch (IOException | RuntimeException ignored) {
            // One incomplete profile should not hide the rest of the installed profiles.
        }
        return false;
    }

    public static boolean open(Shell shell, IProject project, String connection, String task) {
        boolean dsh = connection.startsWith("external:dsh:");
        String id = connection.substring(connection.lastIndexOf(':') + 1);
        if (!id.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,95}") || (dsh && !profiles().contains(id))) {
            MessageDialog.openError(shell,"Подключение","Сохранённый профиль недоступен"); return false;
        }
        try {
            var terminal = LauncherDelegateManager.getInstance().getLauncherDelegate("org.eclipse.tm.terminal.connector.process.launcher.process",false);
            if (terminal == null) throw new IOException("Компонент терминала Eclipse недоступен");
            String command = dsh ? "dsh.cmd" : "opencode.exe";
            var prefs = org.eclipse.core.runtime.preferences.InstanceScope.INSTANCE.getNode("com.codepilot1c.ui");
            String setting = dsh ? "chat.external.dsh" : "chat.external.openCode";
            String remembered = prefs.get(setting, "");
            Path executable = remembered.isBlank() ? null : Path.of(remembered);
            if (executable != null && !Files.isRegularFile(executable)) executable = null;
            for (String folder : System.getenv().getOrDefault("PATH","").split(java.io.File.pathSeparator)) {
                if (executable != null) break;
                if (folder.isBlank()) continue;
                Path directory = Path.of(folder.replace("\"",""));
                if (directory.isAbsolute() && Files.isRegularFile(directory.resolve(command))) {executable=directory.resolve(command); break;}
            }
            if (executable == null) {
                FileDialog browse = new FileDialog(shell,SWT.OPEN);
                browse.setText("Укажите " + command); browse.setFilterExtensions(dsh ? new String[]{"*.cmd","*.exe"} : new String[]{"*.exe"});
                String selected = browse.open(); if (selected == null) return false;
                executable = Path.of(selected).toRealPath();
                prefs.put(setting,executable.toString());
                prefs.flush();
            }
            String script;
            try (var in = ExternalChatLauncher.class.getResourceAsStream("/resources/external-session.ps1")) {
                if (in == null) throw new IOException("В сборке отсутствует сценарий терминала");
                script = new String(in.readAllBytes(),StandardCharsets.UTF_8);
            }
            var processEnvironment = Map.of("EDF_CHAT_PROGRAM",executable.toAbsolutePath().toString(),
                    "EDF_CHAT_PROFILE",id,"EDF_CHAT_KIND",dsh ? "dsh" : "glm","EDF_CHAT_PROMPT",task);
            Path shellPath = Path.of(System.getenv("SystemRoot"),"System32","WindowsPowerShell","v1.0","powershell.exe");
            Map<String,Object> settings = new HashMap<>();
            settings.put("delegateId",terminal.getId());
            settings.put(ITerminalsConnectorConstants.PROP_PROCESS_PATH,shellPath.toString());
            settings.put(ITerminalsConnectorConstants.PROP_PROCESS_ARGS,"-NoLogo -NoProfile -EncodedCommand " +
                    Base64.getEncoder().encodeToString(script.getBytes(StandardCharsets.UTF_16LE)));
            settings.put(ITerminalsConnectorConstants.PROP_PROCESS_WORKING_DIR,project.getLocation().toOSString());
            settings.put(ITerminalsConnectorConstants.PROP_PROCESS_ENVIRONMENT,processEnvironment.entrySet().stream()
                    .map(e -> e.getKey() + "=" + e.getValue()).toArray(String[]::new));
            settings.put(ITerminalsConnectorConstants.PROP_PROCESS_MERGE_ENVIRONMENT,Boolean.TRUE);
            settings.put(ITerminalsConnectorConstants.PROP_FORCE_NEW,Boolean.TRUE);
            settings.put(ITerminalsConnectorConstants.PROP_TITLE,project.getName()+" · "+id);
            terminal.execute(settings,null);
            return true;
        } catch (Exception e) {
            MessageDialog.openError(shell,"Внешний агент",e.getMessage() == null ? "Не удалось открыть терминал" : e.getMessage());
            return false;
        }
    }
}

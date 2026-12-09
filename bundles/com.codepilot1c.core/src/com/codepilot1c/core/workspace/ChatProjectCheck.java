package com.codepilot1c.core.workspace;

import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;

import com.codepilot1c.core.edt.metadata.EdtMetadataGateway;
import com.codepilot1c.core.model.LlmRequest;
import com.codepilot1c.core.model.ToolDefinition;
import com.codepilot1c.core.provider.ILlmProvider;
import com.codepilot1c.core.provider.LlmRequestCancellation;
import com.google.gson.JsonParser;

public final class ChatProjectCheck {
    private ChatProjectCheck() {}

    public static List<IProject> projects() {
        return Arrays.stream(ResourcesPlugin.getWorkspace().getRoot().getProjects())
                .filter(p -> p.isOpen() && p.getLocation() != null)
                .sorted(Comparator.comparing(ChatProjectCheck::isEdt).reversed().thenComparing(IProject::getName)).toList();
    }

    /** Pick only an unambiguous default. Plain Eclipse projects remain available for explicit selection. */
    public static IProject defaultProject(List<IProject> projects) {
        if (projects.size() == 1) return projects.get(0);
        List<IProject> configurations = projects.stream().filter(ChatProjectCheck::isEdt).limit(2).toList();
        return configurations.size() == 1 ? configurations.get(0) : null;
    }

    private static boolean isEdt(IProject project) {
        try {
            for (String nature : project.getDescription().getNatureIds()) {
                if (nature.startsWith("com._1c.g5.v8.dt.") && nature.contains("Nature")) return true;
            }
        } catch (CoreException ignored) {
            // A project may have closed during workspace notification.
        }
        return false;
    }

    public static String configurationName(IProject project) {
        if (!project.isOpen()) throw new IllegalStateException("Проект закрыт");
        var configuration = new EdtMetadataGateway().getConfigurationProvider().getConfiguration(project);
        if (configuration == null || configuration.getName() == null || configuration.getName().isBlank())
            throw new IllegalStateException("В проекте ещё нет доступной модели конфигурации EDT");
        return configuration.getName();
    }

    public static CompletableFuture<String> check(ILlmProvider provider, String sessionId,
            LlmRequestCancellation cancel, Supplier<String> readName) {
        String tool = "read_selected_configuration";
        var request = LlmRequest.builder().providerSessionId(sessionId).stream(false)
                .userMessage("Вызови read_selected_configuration без аргументов, чтобы узнать имя конфигурации 1С.")
                .addTool(new ToolDefinition(tool, "Прочитать имя конфигурации выбранного проекта в EDT.",
                        "{\"type\":\"object\",\"properties\":{},\"additionalProperties\":false}"))
                .toolChoice(LlmRequest.ToolChoice.AUTO).build();
        return provider.complete(request, cancel).thenApplyAsync(reply -> {
            var calls = reply.getToolCalls();
            if (calls.size() != 1 || !tool.equals(calls.get(0).getName()))
                throw new IllegalStateException("Модель ответила без вызова инструмента EDT");
            var arguments = JsonParser.parseString(calls.get(0).getArguments());
            if (!arguments.isJsonObject() || arguments.getAsJsonObject().size() != 0)
                throw new IllegalStateException("Модель передала лишние параметры проверки");
            if (cancel.isCancelled()) throw new java.util.concurrent.CancellationException();
            return readName.get();
        });
    }
}

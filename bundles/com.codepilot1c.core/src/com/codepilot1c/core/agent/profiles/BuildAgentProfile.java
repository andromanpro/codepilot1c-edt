/*
 * Copyright (c) 2024 Example
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, version 3.
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package com.codepilot1c.core.agent.profiles;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com.codepilot1c.core.agent.prompts.AgentPromptTemplates;
import com.codepilot1c.core.agent.prompts.PromptProviderRegistry;
import com.codepilot1c.core.permissions.PermissionDecision;
import com.codepilot1c.core.permissions.PermissionRule;

/**
 * Профиль агента для разработки с полным доступом.
 *
 * <p>Возможности:</p>
 * <ul>
 *   <li>Чтение, редактирование и создание файлов</li>
 *   <li>Выполнение shell команд (с подтверждением)</li>
 *   <li>Поиск по кодовой базе</li>
 *   <li>Максимум 50 шагов</li>
 * </ul>
 *
 * <p>Используется для:</p>
 * <ul>
 *   <li>Реализации новых функций</li>
 *   <li>Исправления багов</li>
 *   <li>Рефакторинга</li>
 *   <li>Написания тестов</li>
 * </ul>
 */
public class BuildAgentProfile implements AgentProfile {

    public static final String ID = "build";

    private static final Set<String> ALLOWED_TOOLS = new HashSet<>(Arrays.asList(
            // Native EDT capabilities for this profile.
            "agent_worker",
            "edt_agent_metrics",
            "edt_bridge_status",
            "edt_capabilities",
            "edt_change_set",
            "edt_check",
            "edt_compare",
            "edt_creation_audit_cleanup",
            "edt_creation_defaults",
            "edt_data_assert",
            "edt_debug_configure",
            "edt_debug_inspect",
            "edt_delete_preview",
            "edt_development_run_cancel",
            "edt_development_run_continue",
            "edt_development_run_start",
            "edt_development_run_status",
            "edt_editor_capture_batch",
            "edt_editor_close",
            "edt_editor_form_preview",
            "edt_editor_gallery",
            "edt_editor_list",
            "edt_editor_open",
            "edt_editor_regions",
            "edt_editor_scroll",
            "edt_editor_select_tab",
            "edt_editor_snapshot",
            "edt_editor_tabs",
            "edt_editor_view",
            "edt_exception_breakpoint",
            "edt_external_build",
            "edt_form_action",
            "edt_form_state",
            "edt_infobase_bind",
            "edt_infobase_cleanup",
            "edt_infobase_identity",
            "edt_infobase_provision",
            "edt_infobase_refresh",
            "edt_infobase_state",
            "edt_update_control",
            "edt_merge_apply",
            "edt_merge_checkpoint",
            "edt_merge_plan",
            "edt_merge_result",
            "edt_operation_status",
            "edt_predefined",
            "edt_process_snapshot",
            "edt_project_create",
            "edt_project_from_application",
            "edt_ready",
            "edt_rename_metadata",
            "edt_result",
            "edt_run_to_line",
            "edt_runner_extension",
            "edt_runner_prepare",
            "edt_runner_profile",
            "edt_runtime_action",
            "edt_runtime_catalog",
            "edt_runtime_execute",
            "edt_runtime_host",
            "edt_runtime_observe",
            "edt_runtime_prepare",
            "edt_session_summary",
            "edt_spreadsheet",
            "edt_task_batch",
            "edt_task_cleanup",
            "edt_task_report",
            "edt_task_session",
            "edt_task_step",
            "edt_task_wait",
            "edt_test_client",
            "edt_test_data",
            "edt_ui_run",
            "edt_update_extension",
            "edt_window",

            "read_file",
            "edit_file",
            "write_file",
            "workspace_copy_transform",
            "workspace_copy_transform_batch",
            "glob",
            "grep",
            "list_files",
            "workspace_import_project",
            "connect_infobase",
            "git_inspect",
            "git_mutate",
            "git_clone_and_import_project",
            "import_project_from_infobase",
            "get_diagnostics",
            "get_bookmarks",
            "get_tasks",
            "edt_content_assist",
            "edt_find_references",
            "edt_metadata_details",
            "scan_metadata_index",
            "edt_get_configuration_properties",
            "edt_get_problem_summary",
            "edt_get_tags",
            "edt_get_objects_by_tags",
            "edt_list_modules",
            "edt_get_module_structure",
            "edt_search_in_code",
            "edt_get_method_call_hierarchy",
            "edt_get_project_call_graph",
            "edt_go_to_definition",
            "edt_get_symbol_info",
            "dcs_manage",
            "extension_manage",
            "migrate_to_extension_native",
            "external_manage",
            "edt_external_smoke",
            "edt_extension_smoke",
            "edt_field_type_candidates",
            "inspect_platform_reference",
            "bsl_symbol_at_position",
            "bsl_type_at_position",
            "bsl_scope_members",
            "bsl_list_methods",
            "bsl_get_method_body",
            "bsl_analyze_method",
            "bsl_module_context",
            "bsl_module_exports",
            "edt_validate_request",
            "create_metadata",
            "create_form",
            "copy_managed_form",
            "apply_form_recipe",
            "inspect_form_layout",
            "add_metadata_child",
            "ensure_module_artifact",
            "update_metadata",
            "mutate_form_model",
            "delete_metadata",
            "render_template",
            "inspect_template",
            "author_yaxunit_tests",
            "run_yaxunit_tests",
            "debug_yaxunit_tests",
            "start_profiling",
            "get_profiling_results",
            "set_breakpoint",
            "remove_breakpoint",
            "list_breakpoints",
            "wait_for_break",
            "get_variables",
            "step",
            "resume",
            "evaluate_expression",
            "debug_status",
            "edt_diagnostics",
            "update_infobase_status",
            "qa_inspect",
            "qa_generate",
            "qa_run",
            "qa_prepare_form_context",
            "qa_plan_scenario",
            "qa_validate_feature",
            "skill",
            "task",
            "discover_tools",
            "remember_fact"
    ));

    @Override
    public String getId() {
        return ID;
    }

    @Override
    public String getName() {
        return "Разработка";
    }

    @Override
    public String getDescription() {
        return "Полный доступ для разработки: чтение, редактирование файлов. " +
               "Используйте для реализации функций и исправления багов.";
    }

    @Override
    public Set<String> getAllowedTools() {
        return ALLOWED_TOOLS;
    }

    @Override
    public List<PermissionRule> getDefaultPermissions() {
        return Arrays.asList(
                // Read tools - allow
                PermissionRule.allow("read_file").forAllResources(),
                PermissionRule.allow("glob").forAllResources(),
                PermissionRule.allow("grep").forAllResources(),
                PermissionRule.allow("list_files").forAllResources(),
                PermissionRule.allow("git_inspect").forAllResources(),
                PermissionRule.allow("get_diagnostics").forAllResources(),
                PermissionRule.allow("get_bookmarks").forAllResources(),
                PermissionRule.allow("get_tasks").forAllResources(),
                PermissionRule.allow("edt_content_assist").forAllResources(),
                PermissionRule.allow("edt_find_references").forAllResources(),
                PermissionRule.allow("edt_metadata_details").forAllResources(),
                PermissionRule.allow("scan_metadata_index").forAllResources(),
                PermissionRule.allow("edt_get_configuration_properties").forAllResources(),
                PermissionRule.allow("edt_get_problem_summary").forAllResources(),
                PermissionRule.allow("edt_get_tags").forAllResources(),
                PermissionRule.allow("edt_get_objects_by_tags").forAllResources(),
                PermissionRule.allow("edt_list_modules").forAllResources(),
                PermissionRule.allow("edt_get_module_structure").forAllResources(),
                PermissionRule.allow("edt_search_in_code").forAllResources(),
                PermissionRule.allow("edt_get_method_call_hierarchy").forAllResources(),
                PermissionRule.allow("edt_get_project_call_graph").forAllResources(),
                PermissionRule.allow("edt_go_to_definition").forAllResources(),
                PermissionRule.allow("edt_get_symbol_info").forAllResources(),
                PermissionRule.allow("edt_extension_smoke").forAllResources(),
                PermissionRule.allow("edt_external_smoke").forAllResources(),
                PermissionRule.allow("edt_field_type_candidates").forAllResources(),
                PermissionRule.allow("inspect_platform_reference").forAllResources(),
                PermissionRule.allow("bsl_symbol_at_position").forAllResources(),
                PermissionRule.allow("bsl_type_at_position").forAllResources(),
                PermissionRule.allow("bsl_scope_members").forAllResources(),
                PermissionRule.allow("bsl_list_methods").forAllResources(),
                PermissionRule.allow("bsl_get_method_body").forAllResources(),
                PermissionRule.allow("bsl_analyze_method").forAllResources(),
                PermissionRule.allow("bsl_module_context").forAllResources(),
                PermissionRule.allow("bsl_module_exports").forAllResources(),
                PermissionRule.allow("edt_validate_request").forAllResources(),
                PermissionRule.allow("inspect_form_layout").forAllResources(),
                PermissionRule.allow("inspect_template").forAllResources(),
                PermissionRule.allow("qa_inspect").forAllResources(),
                PermissionRule.ask("qa_generate")
                        .withDescription("QA генерация: init/migrate config, compile feature")
                        .forAllResources(),
                PermissionRule.allow("qa_run").forAllResources(),
                PermissionRule.allow("qa_plan_scenario").forAllResources(),
                PermissionRule.allow("qa_validate_feature").forAllResources(),
                PermissionRule.allow("get_profiling_results").forAllResources(),
                PermissionRule.allow("update_infobase_status").forAllResources(),
                PermissionRule.allow("skill").forAllResources(),
                PermissionRule.allow("task").forAllResources(),
                PermissionRule.allow("discover_tools").forAllResources(),
                PermissionRule.allow("remember_fact").forAllResources(),

                // Write tools - ask
                PermissionRule.ask("edit_file")
                        .withDescription("Редактирование файлов")
                        .forAllResources(),
                PermissionRule.ask("write_file")
                        .withDescription("Создание файлов")
                        .forAllResources(),
                PermissionRule.ask("workspace_copy_transform")
                        .withDescription("Копирование workspace файла с заменами")
                        .forAllResources(),
                PermissionRule.ask("workspace_copy_transform_batch")
                        .withDescription("Пакетное копирование workspace файлов с заменами")
                        .forAllResources(),
                PermissionRule.ask("workspace_import_project")
                        .withDescription("Импорт проекта в workspace")
                        .forAllResources(),
                PermissionRule.ask("connect_infobase")
                        .withDescription("Подключение инфобазы к EDT проекту")
                        .forAllResources(),
                PermissionRule.ask("git_mutate")
                        .withDescription("Мутирующие git-операции")
                        .forAllResources(),
                PermissionRule.ask("git_clone_and_import_project")
                        .withDescription("Клонирование git-репозитория и импорт проекта")
                        .forAllResources(),
                PermissionRule.ask("import_project_from_infobase")
                        .withDescription("Импорт EDT проекта из связанной инфобазы через standalone server")
                        .forAllResources(),
                PermissionRule.ask("create_metadata")
                        .withDescription("Создание объектов метаданных EDT")
                        .forAllResources(),
                PermissionRule.ask("create_form")
                        .withDescription("Создание управляемых форм EDT")
                        .forAllResources(),
                PermissionRule.ask("copy_managed_form")
                        .withDescription("Копирование управляемой формы EDT")
                        .forAllResources(),
                PermissionRule.ask("apply_form_recipe")
                        .withDescription("Применение рецепта управляемой формы EDT")
                        .forAllResources(),
                PermissionRule.ask("extension_manage")
                        .withDescription("Управление расширениями конфигурации EDT")
                        .forAllResources(),
                PermissionRule.ask("migrate_to_extension_native")
                        .withDescription("Планирование native migration в расширение EDT")
                        .forAllResources(),
                PermissionRule.ask("external_manage")
                        .withDescription("Управление внешними обработками и отчётами EDT")
                        .forAllResources(),
                PermissionRule.ask("dcs_manage")
                        .withDescription("Управление схемами компоновки данных")
                        .forAllResources(),
                PermissionRule.ask("add_metadata_child")
                        .withDescription("Создание вложенных объектов метаданных EDT")
                        .forAllResources(),
                PermissionRule.ask("ensure_module_artifact")
                        .withDescription("Создание/подготовка файлов модулей EDT")
                        .forAllResources(),
                PermissionRule.ask("update_metadata")
                        .withDescription("Обновление свойств объектов метаданных EDT")
                        .forAllResources(),
                PermissionRule.ask("mutate_form_model")
                        .withDescription("Обновление модели управляемых форм EDT")
                        .forAllResources(),
                PermissionRule.ask("delete_metadata")
                        .withDescription("Удаление объектов метаданных EDT")
                        .forAllResources(),
                PermissionRule.ask("render_template")
                        .withDescription("Генерация содержимого макета печатной формы")
                        .forAllResources(),
                PermissionRule.ask("author_yaxunit_tests")
                        .withDescription("Генерация/обновление автотестов YAxUnit")
                        .forAllResources(),
                PermissionRule.ask("run_yaxunit_tests")
                        .withDescription("Запуск автотестов YAxUnit")
                        .forAllResources(),
                PermissionRule.ask("debug_yaxunit_tests")
                        .withDescription("Запуск автотестов YAxUnit в режиме отладки")
                        .forAllResources(),
                PermissionRule.ask("start_profiling")
                        .withDescription("Запуск/остановка EDT profiling")
                        .forAllResources(),
                PermissionRule.ask("set_breakpoint")
                        .withDescription("Установка точки останова EDT")
                        .forAllResources(),
                PermissionRule.ask("remove_breakpoint")
                        .withDescription("Удаление точки останова EDT")
                        .forAllResources(),
                PermissionRule.allow("list_breakpoints").forAllResources(),
                PermissionRule.allow("wait_for_break").forAllResources(),
                PermissionRule.allow("get_variables").forAllResources(),
                PermissionRule.ask("step")
                        .withDescription("Шаг отладчика EDT")
                        .forAllResources(),
                PermissionRule.ask("resume")
                        .withDescription("Продолжение выполнения debug target EDT")
                        .forAllResources(),
                PermissionRule.ask("evaluate_expression")
                        .withDescription("Вычисление выражения в debug frame EDT")
                        .forAllResources(),
                PermissionRule.allow("debug_status").forAllResources(),
                PermissionRule.ask("qa_prepare_form_context")
                        .withDescription("Подготовка QA контекста формы с автосозданием default формы при отсутствии")
                        .forAllResources(),
                PermissionRule.ask("edt_diagnostics")
                        .withDescription("EDT диагностика: smoke, trace, анализ ошибок, обновление ИБ, запуск")
                        .forAllResources()
		        );
	    }

    @Override
    public String getSystemPromptAddition() {
        String defaultPrompt = AgentPromptTemplates.buildBuildPrompt();
        return PromptProviderRegistry.getInstance().getSystemPromptAddition(getId(), defaultPrompt);
    }

    @Override
    public int getMaxSteps() {
        return 50;
    }

    @Override
    public long getTimeoutMs() {
        return 10 * 60 * 1000; // 10 minutes
    }

    @Override
    public boolean isReadOnly() {
        return false;
    }

    @Override
    public boolean canExecuteShell() {
        return false;
    }

    @Override
    public DynamicToolCapability getDynamicToolGrant() {
        return DynamicToolCapability.MUTATING;
    }
}

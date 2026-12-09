// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.tools.file;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;

import com.codepilot1c.core.edt.editor.EdtEditorService;
import com.codepilot1c.core.edt.forms.ordinary.OrdinaryFormArtifact;
import com.codepilot1c.core.edt.forms.ordinary.OrdinaryFormDrafts;
import com.codepilot1c.core.internal.VibeCorePlugin;
import com.codepilot1c.core.tools.AbstractTool;
import com.codepilot1c.core.tools.ToolMeta;
import com.codepilot1c.core.tools.ToolParameters;
import com.codepilot1c.core.tools.ToolResult;
import com.google.gson.Gson;

@ToolMeta(name = "edt_ordinary_form", category = "workspace", mutating = true, tags = {"workspace", "edt", "forms"})
public final class EdtOrdinaryFormTool extends AbstractTool {
    private static final int MODULE_OUTPUT_LIMIT = 40_000;

    @Override
    public String getDescription() {
        return "Inspect an ordinary Form.oform, edit an existing localized title in layout versions 25–27, "
                + "or replace one exact fragment of its BSL module. Writes require the inspected SHA-256 "
                + "and preserve the other entries. Use prepare_draft, inspect_draft and apply_draft to preserve "
                + "a proposal across revision conflicts. Apply requires the SHA-256 of the saved form just reviewed. "
                + "Deliver and verify changes in the thick client.";
    }

    @Override
    public String getParameterSchema() {
        return """
                {"type":"object","additionalProperties":false,
                 "properties":{
                   "action":{"enum":["inspect","replace_module_text","set_title","prepare_draft","inspect_draft","apply_draft","discard_draft"]},
                   "draft_action":{"enum":["replace_module_text","set_title"],"description":"Patch stored by prepare_draft."},
                   "draft_id":{"type":"string","description":"Exact draft ID from prepare_draft."},
                   "project":{"type":"string","minLength":1},
                   "path":{"type":"string","description":"Exact project-relative src/.../Form.oform path"},
                   "include_module":{"type":"boolean","default":false},
                   "expected_sha256":{"type":"string","pattern":"^[0-9a-f]{64}$"},
                   "old_text":{"type":"string","minLength":1},
                   "new_text":{"type":"string"},
                   "language":{"type":"string","minLength":1},
                   "title":{"type":"string"}
                 },
                 "required":["action","project","path"]}
                """;
    }

    @Override
    public boolean requiresConfirmation() {
        return true;
    }

    @Override
    protected CompletableFuture<ToolResult> doExecute(ToolParameters parameters) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                var args = parameters.getRaw();
                var file = resolveFile(text(args, "project"), text(args, "path"));
                var result = new LinkedHashMap<String, Object>();
                String action = text(args, "action");
                if (action.endsWith("_draft")) {
                    return draft(file, action, args);
                }
                if ("inspect".equals(action)) {
                    byte[] bytes = read(file);
                    result.putAll(describe(new OrdinaryFormArtifact(bytes), args));
                    result.put("sha256", sha(bytes));
                } else {
                    ensureCleanEditor(file);
                    result.putAll(write(file, text(args, "expected_sha256"), args,
                            artifact -> patch(artifact, action, args).apply(artifact)));
                }
                result.put("project", file.getProject().getName());
                result.put("path", file.getProjectRelativePath().toPortableString());
                var json = new Gson().toJsonTree(result).getAsJsonObject();
                return ToolResult.success(json.toString(), json);
            } catch (Exception error) {
                return ToolResult.failure("edt_ordinary_form: " + error.getMessage());
            }
        });
    }

    private static ToolResult draft(IFile file, String action, Map<String, Object> args) throws Exception {
        var plugin = VibeCorePlugin.getDefault();
        if (plugin == null) {
            throw new IllegalStateException("EDT plug-in state is unavailable");
        }
        var store = new OrdinaryFormDrafts(plugin.getStateLocation().append("ordinary-form-drafts").toFile().toPath());
        String relative = file.getProjectRelativePath().toPortableString();
        var target = new OrdinaryFormDrafts.Target(file.getProject().getLocationURI().toString(), relative);
        if ("discard_draft".equals(action)) {
            String id = text(args, "draft_id");
            store.discard(id, target);
            return result(Map.of("draft_id", id, "discarded", true));
        }

        if ("prepare_draft".equals(action)) {
            byte[] baseline = read(file);
            String baselineSha = requireRevision(baseline, text(args, "expected_sha256"));
            var artifact = new OrdinaryFormArtifact(baseline);
            var patch = patch(artifact, text(args, "draft_action"), args);
            patch.apply(artifact);
            artifact.bytes();
            return result(describeDraft(file, store.create(target, baselineSha, patch)));
        }
        var draft = store.read(text(args, "draft_id"), target);
        return switch (action) {
            case "inspect_draft" -> result(describeDraft(file, draft));
            case "apply_draft" -> applyDraft(file, draft, args);
            default -> throw new IllegalArgumentException("Unknown ordinary-form draft action");
        };
    }

    private static ToolResult applyDraft(IFile file, OrdinaryFormDrafts.Draft draft,
            Map<String, Object> args) throws Exception {
        try {
            ensureCleanEditor(file);
            var applied = write(file, text(args, "expected_sha256"), args, draft.patch()::apply);
            applied.put("draft_id", draft.id());
            return result(applied);
        } catch (CoreException | IllegalArgumentException | IllegalStateException conflict) {
            var details = new Gson().toJsonTree(describeDraft(file, draft)).getAsJsonObject();
            return ToolResult.failure("Could not confirm the ordinary-form update. Draft retained: "
                    + conflict.getMessage(), details);
        }
    }

    private static Map<String, Object> describeDraft(IFile file, OrdinaryFormDrafts.Draft draft) throws Exception {
        var draftPatch = draft.patch();
        var out = new LinkedHashMap<String, Object>();
        out.put("draft_id", draft.id());
        out.put("project", file.getProject().getName());
        out.put("path", file.getProjectRelativePath().toPortableString());
        out.put("base_sha256", draft.baseSha256());
        out.put("patch", draftPatch);
        byte[] currentBytes = read(file, true);
        String currentSha = sha(currentBytes);
        out.put("current_sha256", currentSha);
        out.put("file_changed", !currentSha.equals(draft.baseSha256()));
        out.put("editor_dirty", EdtEditorService.getInstance().hasDirtyEditor(file));
        try {
            var current = new OrdinaryFormArtifact(currentBytes);
            if ("set_title".equals(draftPatch.action())) {
                out.put("current_title", current.titles().get(draftPatch.language()));
            } else {
                String module = current.module();
                if (module != null) {
                    out.put("current_module", module.substring(0, Math.min(module.length(), MODULE_OUTPUT_LIMIT)));
                    out.put("current_module_truncated", module.length() > MODULE_OUTPUT_LIMIT);
                }
            }
            draftPatch.apply(current);
            current.bytes();
            out.put("patch_applicable", true);
        } catch (IllegalArgumentException noLongerApplicable) {
            out.put("patch_applicable", false);
            out.put("patch_problem", noLongerApplicable.getMessage());
        }
        return out;
    }

    private static OrdinaryFormDrafts.Patch patch(OrdinaryFormArtifact baseline, String action, Map<String, Object> args) {
        return switch (action) {
            case "replace_module_text" -> new OrdinaryFormDrafts.Patch(action, null,
                    text(args, "old_text"), text(args, "new_text"));
            case "set_title" -> {
                String language = text(args, "language");
                String previous = baseline.titles().get(language);
                if (previous == null) {
                    throw new IllegalArgumentException("The form has no title in the requested language");
                }
                yield new OrdinaryFormDrafts.Patch(action, language, previous, text(args, "title"));
            }
            default -> throw new IllegalArgumentException("Unknown ordinary-form patch action");
        };
    }

    private static void ensureCleanEditor(IFile file) throws Exception {
        if (EdtEditorService.getInstance().hasDirtyEditor(file)) {
            throw new IllegalStateException("DIRTY_EDITOR: review and save the current editor before applying the draft");
        }
    }

    private static String requireRevision(byte[] saved, String expected) {
        String current = sha(saved);
        if (!current.equals(expected)) {
            throw new IllegalArgumentException("STALE_FORM: inspect the current ordinary form again");
        }
        return current;
    }

    private static Map<String, Object> write(IFile file, String expected, Map<String, Object> args,
            Consumer<OrdinaryFormArtifact> apply) throws CoreException {
        var result = new LinkedHashMap<String, Object>();
        file.getWorkspace().run(monitor -> {
            try {
                byte[] before = read(file);
                requireRevision(before, expected);
                var artifact = new OrdinaryFormArtifact(before);
                apply.accept(artifact);
                byte[] after = artifact.bytes();
                var description = describe(new OrdinaryFormArtifact(after), args);
                boolean changed = !Arrays.equals(before, after);
                if (changed) {
                    file.setContents(new ByteArrayInputStream(after), IResource.KEEP_HISTORY, monitor);
                }
                result.putAll(description);
                result.put("sha256", sha(after));
                result.put("changed", changed);
                result.put("project", file.getProject().getName());
                result.put("path", file.getProjectRelativePath().toPortableString());
            } catch (IOException | IllegalArgumentException invalid) {
                throw new CoreException(new Status(IStatus.ERROR, "com.codepilot1c.core", invalid.getMessage(), invalid));
            }
        }, file, 0, null);
        return result;
    }

    private static ToolResult result(Map<String, Object> payload) {
        var json = new Gson().toJsonTree(payload).getAsJsonObject();
        return ToolResult.success(json.toString(), json);
    }

    private static IFile resolveFile(String projectName, String relativePath) {
        var parts = Arrays.asList(relativePath.split("/", -1));
        if (parts.size() < 4 || !"src".equals(parts.get(0)) || !parts.get(parts.size() - 1).equals("Form.oform")
                || !(parts.contains("Forms") || "CommonForms".equals(parts.get(1))) || relativePath.contains("\\")
                || relativePath.contains(":") || parts.stream().anyMatch(part -> part.isBlank() || part.equals(".") || part.equals(".."))) {
            throw new IllegalArgumentException("Use the exact project-relative path to a Form.oform in src");
        }
        var project = ResourcesPlugin.getWorkspace().getRoot().getProject(projectName);
        if (!project.isOpen() || project.getLocation() == null) {
            throw new IllegalArgumentException("The EDT project is closed or unavailable");
        }
        var file = project.getFile(relativePath);
        var root = project.getLocation().toFile().toPath();
        if (!file.exists() || file.getLocation() == null || WorkspacePathContainment.isLinkedResource(file)
                || !WorkspacePathContainment.isContained(root, root, file.getLocation().toFile().toPath())) {
            throw new IllegalArgumentException("The ordinary form is outside the project or unavailable");
        }
        return file;
    }

    private static byte[] read(IFile file) throws CoreException, IOException {
        return read(file, false);
    }

    private static byte[] read(IFile file, boolean force) throws CoreException, IOException {
        try (var stream = file.getContents(force)) {
            byte[] bytes = stream.readNBytes(OrdinaryFormArtifact.MAX_BYTES + 1);
            if (bytes.length > OrdinaryFormArtifact.MAX_BYTES) throw new IOException("Ordinary form exceeds 16 MiB");
            return bytes;
        }
    }

    private static Map<String, Object> describe(OrdinaryFormArtifact artifact, Map<String, Object> args) {
        var result = new LinkedHashMap<String, Object>();
        result.put("layout_version", artifact.version());
        result.put("titles", artifact.titles());
        if (Boolean.TRUE.equals(args.get("include_module"))) {
            String module = artifact.module();
            if (module != null) {
                result.put("module", module.substring(0, Math.min(module.length(), MODULE_OUTPUT_LIMIT)));
                result.put("module_truncated", module.length() > MODULE_OUTPUT_LIMIT);
            }
        }
        return result;
    }

    private static String sha(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (java.security.NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }

    private static String text(Map<String, Object> args, String key) {
        if (args.get(key) instanceof String value && value.indexOf('\0') < 0) return value;
        throw new IllegalArgumentException(key + " must be text");
    }
}

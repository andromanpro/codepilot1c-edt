package com.codepilot1c.core.tools.development;
import java.util.concurrent.CompletableFuture;
import com.codepilot1c.core.tools.*;
import com.google.gson.Gson;
@ToolMeta(name="edt_change_set",category="workspace",mutating=true,tags={"workspace","edt"})
public final class EdtChangeSetTool extends AbstractTool {
    @Override public String getDescription(){return "Capture explicit existing project files and current diagnostics (begin), inspect hash/diagnostic deltas and interrupted checked writes (status), make owned UTF-8 edits (write_text), or roll back recorded writes while hashes match (rollback). write_bsl_checked additionally validates the exact saved revision of one src/... .bsl module before and after the write. A new error restores the previous owned revision. If validation or ownership cannot be confirmed, inspect status before continuing. Uses expected_sha256 and optional validation_wait_ms per check. The checked write does not test runtime behaviour. Baseline alone never authorizes restoring other edits. Metadata XML is snapshot/read-only here; use native metadata tools. No Git reset. Paths are project-relative, max 50 files / 8 MB total / 1 MB per file. Unsaved editor changes block writes.";}
    @Override public String getParameterSchema(){return """
        {"type":"object","additionalProperties":false,"properties":{"project":{"type":"string"},"action":{"type":"string","enum":["begin","status","write_text","write_bsl_checked","rollback"]},"files":{"type":"array","items":{"type":"string"},"maxItems":50},"change_set_id":{"type":"string"},"file_path":{"type":"string"},"content":{"type":"string"},"expected_sha256":{"type":"string"},"validation_wait_ms":{"type":"integer","minimum":1,"maximum":30000,"default":5000}},"required":["project","action"],"allOf":[{"if":{"properties":{"action":{"const":"write_bsl_checked"}},"required":["action"]},"then":{"required":["change_set_id","file_path","content","expected_sha256"]},"else":{"not":{"required":["validation_wait_ms"]}}}]}
        """;}
    @Override protected CompletableFuture<ToolResult> doExecute(ToolParameters p){return CompletableFuture.supplyAsync(()->{try{return ToolResult.success(new Gson().toJson(new com.codepilot1c.core.edt.development.EdtChangeSetService().execute(p.getRaw())));}catch(Exception e){return ToolResult.failure("EDT_CHANGE_SET: "+e.getMessage());}});}
}

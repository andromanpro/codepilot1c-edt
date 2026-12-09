package com.codepilot1c.core.tools.development;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import com.google.gson.Gson;
import com.codepilot1c.core.tools.*;
import com.codepilot1c.core.edt.metadata.EdtMetadataService;
@ToolMeta(name="edt_spreadsheet",category="metadata",mutating=true,tags={"workspace","edt"})
public final class EdtSpreadsheetTool extends AbstractTool {
    @Override public String getDescription(){return "Read sparse spreadsheet-template cells/areas or preview/apply a native EDT model patch. Omit patch for read. 1-based patch arrays: cells[{row,col,text|text_by_language|parameter,bold,fontSize,hAlign,vAlign,wrap,replace}], merges/areas[{fromRow,fromCol,toRow,toCol,name}], columnWidths[{col,width}], rowHeights[{row,height}]. text_by_language maps language codes to text and cannot be combined with text or parameter. By default it preserves other translations and the existing template fill. apply=true requires fresh expected_preview_sha256. A successful model commit returns applied=true and a separate export.state (completed, pending or failed). For pending or failed export follow export.nextAction without applying the patch again. New spreadsheet content uses SheetFactory interactive project defaults.";}
    @Override public String getParameterSchema(){return """
        {"type":"object","additionalProperties":false,"properties":{"project":{"type":"string"},"template_fqn":{"type":"string"},"patch":{"type":"object"},"apply":{"type":"boolean","default":false},"expected_preview_sha256":{"type":"string"},"from_row":{"type":"integer","minimum":1,"default":1},"to_row":{"type":"integer","minimum":1,"default":50},"from_col":{"type":"integer","minimum":1,"default":1},"to_col":{"type":"integer","minimum":1,"default":20},"limit":{"type":"integer","minimum":1,"maximum":500,"default":100}},"required":["project","template_fqn"]}
        """;}
    @SuppressWarnings("unchecked")
    @Override protected CompletableFuture<ToolResult> doExecute(ToolParameters parameters) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                var args = parameters.getRaw();
                Map<String, Object> patch = args.get("patch") instanceof Map<?, ?> values
                        ? (Map<String, Object>) values : null;
                var result = new EdtMetadataService().spreadsheetContent((String) args.get("project"),
                        (String) args.get("template_fqn"), patch, Boolean.TRUE.equals(args.get("apply")),
                        (String) args.get("expected_preview_sha256"), n(args, "from_row", 1), n(args, "to_row", 50),
                        n(args, "from_col", 1), n(args, "to_col", 20), n(args, "limit", 100));
                var body = new Gson().toJsonTree(result).getAsJsonObject();
                return ToolResult.success(body.toString(), body);
            } catch (Exception error) {
                return ToolResult.failure("EDT_SPREADSHEET: " + error.getMessage());
            }
        });
    }
    private static int n(Map<String,Object> a,String key,int fallback){return ((Number)a.getOrDefault(key,fallback)).intValue();}
}

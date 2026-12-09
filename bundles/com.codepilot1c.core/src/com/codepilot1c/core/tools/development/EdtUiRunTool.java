// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.tools.development;
import java.util.*;import java.util.concurrent.CompletableFuture;
import com.google.gson.*;
import com.codepilot1c.core.tools.*;
import com.codepilot1c.core.edt.development.*;
import com.codepilot1c.core.tools.workspace.BackgroundJobRegistry;
@ToolMeta(name="edt_ui_run",category="qa",mutating=true,tags={"workspace","edt","sensitive"})
public final class EdtUiRunTool extends AbstractTool {
 public String getDescription(){return "Unified owned UI run via edt.run op=ui. driver=direct(default) preserves TestClient steps and exact expected_window. driver=testpilot uses the packaged TestPilot client with exact expected_form, table_add/table_read, sheet_assert, and named captures. command save_navigation_as lets a later open navigation_from reuse that observed link. TestPilot columns are displayed titles and complete table reads are unordered. driver=web checks a running standalone loopback publication with application_id and expected_binding from resolve_web_client_url. Its semantic steps check rendered tables, fields, commands and dialog messages. Configure codepilot.web.python (with Playwright and pywin32) and codepilot.web.browser in the EDT launch profile. Web supports structured results and automatically closes its owned browser. start requires explicit project/base_uuid/idempotency_key and 1..16 steps with postconditions. A matching key reads its original receipt. cancel retains ownership until original work settles. Cleanup preserves business data, the base and project. Use cleanup_preview/cleanup with plan_sha256. Review unknown outcomes after verified cleanup with the original receipt_sha256. operation_timeout_s bounds execution. Poll the original job through edt_operation_status.";}
 public static JsonObject stepsSchema(String driver){
  return switch(driver){
   case "testpilot"->TestPilotActionContract.stepsSchema();
   case "web"->JsonParser.parseString("""
    {"type":"array","minItems":1,"maxItems":16,"items":{"type":"object","additionalProperties":false,
     "required":["action","expect"],"properties":{
      "action":{"enum":["select_section","command","input","press","observe"]},
      "caption":{"type":"string","minLength":1,"maxLength":1200},
      "field":{"type":"string","minLength":1,"maxLength":1200},
      "value":{"type":"string","maxLength":1200},
      "key":{"enum":["Enter","Escape","Shift+F11"]},
      "highlight_elements":{"type":"array","minItems":1,"maxItems":8,"uniqueItems":true,
       "items":{"type":"string","minLength":1,"maxLength":128},"description":"Exact web form element names. Save original and marked viewport PNGs after verifying the postcondition and stable geometry."},
      "expect":{"type":"object","minProperties":1,"additionalProperties":false,"properties":{
       "command":{"type":"string","minLength":1,"maxLength":1200},
       "message":{"type":"string","minLength":1,"maxLength":1200},
       "unclipped_spreadsheet":{"type":"string","minLength":1,"maxLength":1200,"description":"Name of a rendered spreadsheet field. Observe its visible cells and fail when text is clipped or observation is incomplete."},
       "field":{"type":"object","additionalProperties":false,"required":["id","value"],"properties":{
        "id":{"type":"string","minLength":1,"maxLength":1200},"value":{"type":["string","boolean"]}}},
       "table":{"type":"object","additionalProperties":false,"required":["name","columns","rendered_rows"],"properties":{
        "name":{"type":"string","minLength":1,"maxLength":1200},
        "columns":{"type":"array","minItems":1,"maxItems":32,"items":{"type":"string","maxLength":1200}},
        "rendered_rows":{"type":"array","maxItems":50,"items":{"type":"array","minItems":1,"maxItems":32,"items":{"type":"string","maxLength":1200}}}}}}}},
     "allOf":[
      {"if":{"properties":{"action":{"enum":["select_section","command"]}}},"then":{"required":["caption"]}},
      {"if":{"properties":{"action":{"const":"input"}}},"then":{"required":["field","value"]}},
      {"if":{"properties":{"action":{"const":"press"}}},"then":{"required":["key"]}}]}}
    """).getAsJsonObject();
   default->JsonParser.parseString(new EdtFormActionTool().getParameterSchema()).getAsJsonObject()
     .getAsJsonObject("properties").getAsJsonObject("steps").deepCopy();
  };
 }
 public String getParameterSchema(){var schema=JsonParser.parseString("""
 {"type":"object","additionalProperties":false,"required":["action"],"properties":{"action":{"enum":["start","status","details","cancel","review_preview","review","cleanup_preview","cleanup"]},"project":{"type":"string"},"base_uuid":{"type":"string"},"idempotency_key":{"type":"string","maxLength":256},"client_kind":{"enum":["thin","thick"],"default":"thin"},"readiness_timeout_s":{"type":"integer","minimum":10,"maximum":180,"default":90},"capture":{"enum":["none","final","on_failure","final_and_failure"],"default":"on_failure"},"auto_cleanup":{"type":"boolean","default":true},"operation_timeout_s":{"type":"integer","minimum":5,"maximum":300,"default":25},"ui_run_id":{"type":"string","pattern":"^ui-[a-f0-9]{64}$"},"expected_plan_sha256":{"type":"string","pattern":"^[a-f0-9]{64}$"},"expected_receipt_sha256":{"type":"string","pattern":"^[a-f0-9]{64}$"},"verified_outcome":{"type":"string","minLength":1,"maxLength":4096}}}
 """).getAsJsonObject();
 var properties=schema.getAsJsonObject("properties");
 properties.add("driver",JsonParser.parseString("{\"enum\":[\"direct\",\"testpilot\",\"web\"],\"default\":\"direct\"}"));
 properties.add("application_id",JsonParser.parseString("{\"type\":\"string\",\"minLength\":1,\"maxLength\":256}"));
 properties.add("expected_binding",JsonParser.parseString("{\"type\":\"string\",\"pattern\":\"^[0-9a-f]{64}$\"}"));
 var direct=stepsSchema("direct");
 var testpilot=stepsSchema("testpilot");
 var web=stepsSchema("web");
 var combined=new JsonObject();var alternatives=new JsonArray();alternatives.add(direct);alternatives.add(testpilot);alternatives.add(web);combined.add("anyOf",alternatives);properties.add("steps",combined);
 var condition=JsonParser.parseString("{\"if\":{\"required\":[\"driver\"],\"properties\":{\"driver\":{\"const\":\"testpilot\"}}},\"then\":{\"properties\":{}},\"else\":{\"properties\":{}}}").getAsJsonObject();
 condition.getAsJsonObject("then").getAsJsonObject("properties").add("steps",testpilot);
 condition.getAsJsonObject("else").getAsJsonObject("properties").add("steps",direct);
 var webCondition=JsonParser.parseString("{\"if\":{\"required\":[\"driver\"],\"properties\":{\"driver\":{\"const\":\"web\"}}},\"then\":{\"properties\":{}},\"else\":{}}").getAsJsonObject();
 webCondition.getAsJsonObject("then").getAsJsonObject("properties").add("steps",web);
 webCondition.add("else",condition);
 var constraints=new JsonArray();constraints.add(webCondition);schema.add("allOf",constraints);
 return TestClientAccess.addUserSchema(TestClientDelivery.addSchemaFields(schema)).toString();}
 protected CompletableFuture<ToolResult> doExecute(ToolParameters p){try{var s=UiRunService.workspace();var a=new LinkedHashMap<>(p.getRaw());String action=p.requireString("action");a.remove("action");Object out;
  Object driver=action.equals("start")?a.get("driver"):s.details(p.requireString("ui_run_id")).get("driver");
  for(String tool:"web".equals(driver)?UiRunBackend.webDependencies():UiRunBackend.dependencies())UiRunBackendPermission.check(tool);
  if(action.equals("start"))out=s.start(a);
  else{if(!(action.equals("cleanup")?Set.of("ui_run_id","expected_plan_sha256"):action.equals("review")?Set.of("ui_run_id","expected_receipt_sha256","verified_outcome"):Set.of("ui_run_id")).containsAll(a.keySet()))throw new IllegalArgumentException("Field does not apply to action");String id=p.requireString("ui_run_id");out=switch(action){case "status"->s.status(id);case "details"->s.details(id);case "cancel"->s.cancel(id);case "review_preview"->s.reviewPreview(id);case "review"->s.review(id,p.requireString("expected_receipt_sha256"),p.requireString("verified_outcome"));case "cleanup_preview"->s.cleanupPreview(id);case "cleanup"->Map.of("job_id",BackgroundJobRegistry.getInstance().startJob("ui-run-cleanup",()->new Gson().toJson(s.cleanup(id,p.requireString("expected_plan_sha256")))),"ui_run_id",id,"next_tool","edt_operation_status");default->throw new IllegalArgumentException("Unknown UI run action");};}
  return CompletableFuture.completedFuture(ToolResult.success(new GsonBuilder().serializeNulls().create().toJson(out)));
 }catch(Exception e){return CompletableFuture.completedFuture(ToolResult.failure("edt_ui_run: "+(e instanceof IllegalArgumentException?e.getMessage():e.getClass().getSimpleName()+"; inspect original run and contract")));}}
 private static class UiRunBackendPermission {static void check(String tool){var cfg=com.codepilot1c.core.mcp.host.McpHostConfigStore.getInstance().load();if(cfg.getMutationPolicy()!=com.codepilot1c.core.mcp.host.McpHostConfig.MutationPolicy.ALLOW||!new com.codepilot1c.core.mcp.host.DefaultMcpToolExposurePolicy(cfg).isExposed(tool))throw new IllegalStateException("Dependency unavailable");}}
}

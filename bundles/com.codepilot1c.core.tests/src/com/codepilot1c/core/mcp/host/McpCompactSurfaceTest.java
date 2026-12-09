// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.mcp.host;
import org.junit.Test;
import static org.junit.Assert.*;
import java.util.*;
public class McpCompactSurfaceTest {
 static Map<String,Object> tool(String name,boolean read){return Map.of("name",name,"description","Description "+name,"inputSchema",Map.of("type","object","properties",Map.of("value",Map.of("type","string"))),"annotations",Map.of("readOnlyHint",read,"destructiveHint",!read));}
 static List<Map<String,Object>> catalog(){return List.of(tool("edt_bridge_status",true),tool("search_in_code",true),tool("get_module_structure",true),tool("create_metadata",false),tool("edt_compare",true),tool("edt_check",false),tool("edt_test_client",false),tool("edt_debug_inspect",true),tool("edt_operation_status",true));}
 @Test public void nineDomainsPlusHelpAreSmallAndSeparate(){var definitions=McpCompactSurface.definitions(catalog());assertEquals(10,definitions.size());assertEquals(10,definitions.stream().map(d->d.get("name")).distinct().count());for(var d:definitions){assertTrue(McpCompactSurface.isFacade((String)d.get("name")));assertFalse(d.toString().contains("create_metadata"));}}
 @Test public void exactOriginalArgumentsPassThrough(){var args=Map.<String,Object>of("value","x","validation_token","token");var call=McpCompactSurface.decode("edt.edit",Map.of("op","create_metadata","args",args),catalog());assertEquals("create_metadata",call.operation());assertEquals(args,call.arguments());}
 @Test public void helpSchemaAdvertisesOnlyAcceptedWrapperAndTypedDiscoveryArguments() {
  var definition = McpCompactSurface.definitions(catalog()).stream()
          .filter(row -> "edt.help".equals(row.get("name"))).findFirst().orElseThrow();
  var properties = (Map<?, ?>) ((Map<?, ?>) definition.get("inputSchema")).get("properties");
  assertEquals(Set.of("args"), properties.keySet());
  var arguments = (Map<?, ?>) ((Map<?, ?>) properties.get("args")).get("properties");
  assertEquals(Set.of("action", "group", "op", "ops", "filter", "offset", "limit"), arguments.keySet());
  assertEquals("array", ((Map<?, ?>) arguments.get("ops")).get("type"));
  var rules = (List<?>) ((Map<?, ?>) properties.get("args")).get("allOf");
  assertEquals(List.of(Map.of("required", List.of("op")), Map.of("required", List.of("ops"))),
          ((Map<?, ?>) ((Map<?, ?>) rules.get(0)).get("then")).get("oneOf"));
  assertEquals(List.of("ops"), ((Map<?, ?>) ((Map<?, ?>) rules.get(1)).get("then")).get("required"));
  var request = Map.<String, Object>of("args", Map.of("action", "contracts", "ops", List.of("get_module_structure")));
  var decoded = McpCompactSurface.decode("edt.help", request, catalog());
  assertEquals(List.of(McpCompactSurface.help(Map.of("action", "contract", "op", "get_module_structure"), catalog())),
          McpCompactSurface.help(decoded.arguments(), catalog()).get("contracts"));
 }
 @Test public void helpCanInferTheReadOnlyActionFromExactOperationArguments() {
  var tools = catalog();
  var op = "get_module_structure";
  assertEquals(McpCompactSurface.help(Map.of("action", "contract", "op", op), tools),
          McpCompactSurface.help(Map.of("op", op), tools));
  assertEquals(McpCompactSurface.help(Map.of("action", "contracts", "ops", List.of(op)), tools),
          McpCompactSurface.help(Map.of("ops", List.of(op)), tools));
  assertThrows(IllegalArgumentException.class,
          () -> McpCompactSurface.help(Map.of("op", op, "ops", List.of(op)), tools));
 }
 @Test public void compactClosedSchemaNamesTheMistypedArgumentBeforeDispatch() {
  var tool = new LinkedHashMap<>(tool("get_module_structure", true));
  tool.put("inputSchema", Map.of("type", "object", "additionalProperties", false,
          "properties", Map.of("project_name", Map.of("type", "string"))));
  var request = Map.<String, Object>of("op", "get_module_structure", "args", Map.of("projectName", "P"));
  var failure = assertThrows(IllegalArgumentException.class,
          () -> McpCompactSurface.decode("edt.inspect", request, List.of(tool)));
  assertTrue(failure.getMessage().contains("Unknown parameter args.projectName"));
  assertTrue(failure.getMessage().contains("use args.project_name"));
 }
 @Test public void noOperationRunsWhenOnlyDiscovering(){assertEquals("@help",McpCompactSurface.decode("edt.edit",Map.of(),catalog()).operation());assertEquals("@route",McpCompactSurface.decode("edt.run",Map.of("op","route","args",Map.of()),catalog()).operation());}
 @Test public void wrongDomainAndUnexposedOperationsRefuse(){for(var request:List.of(Map.<String,Object>of("op","create_metadata"),Map.<String,Object>of("op","not_exposed"))){try{McpCompactSurface.decode("edt.inspect",request,catalog());fail();}catch(IllegalArgumentException expected){}}}
 @Test public void malformedWrappersRefuse(){for(var request:List.of(Map.<String,Object>of("op","create_metadata","args","bad"),Map.<String,Object>of("op",true),Map.<String,Object>of("unexpected",1),Map.<String,Object>of("args",Map.of("x",1)))){try{McpCompactSurface.decode("edt.edit",request,catalog());fail();}catch(IllegalArgumentException expected){}}}
 @Test public void fullContractAndPagedCatalogPreserveEveryOperation(){var all=new ArrayList<Object>();for(int offset=0;offset<9;offset+=2){var r=McpCompactSurface.help(Map.of("action","operations","offset",offset,"limit",2),catalog());all.addAll((List<?>)r.get("operations"));}assertEquals(10,all.size());var c=McpCompactSurface.help(Map.of("action","contract","op","create_metadata"),catalog());assertEquals("edt.edit",c.get("entry"));assertEquals(catalog().get(3),c.get("contract"));}
 @Test public void batchedContractsMatchSingleContractsInRequestedOrder() {
  var tools = catalog();
  var ops = List.of("create_metadata", "get_module_structure", "route");
  var expected = ops.stream().map(op -> McpCompactSurface.help(
          Map.of("action", "contract", "op", op), tools)).toList();
  assertEquals(expected, McpCompactSurface.help(Map.of("action", "contracts", "ops", ops), tools).get("contracts"));
 }
 @Test public void batchedContractsRespectExposureAndBounds() {
  var tools = List.of(tool("edt_bridge_status", true));
  for (var ops : List.of(List.of(), List.of("create_metadata"), List.of("edt_bridge_status", "edt_bridge_status"),
          Collections.nCopies(9, "edt_bridge_status"), List.of("edt_bridge_status", 42))) {
   assertThrows(IllegalArgumentException.class, () -> McpCompactSurface.help(
           Map.of("action", "contracts", "ops", ops), tools));
  }
  assertThrows(IllegalArgumentException.class, () -> McpCompactSurface.help(
          Map.of("action", "contracts", "group", "edt.edit", "ops", List.of("edt_bridge_status")), tools));
 }
 @Test public void helpIdentifiesTheUnresolvableOperation() {
  var tools = catalog();
  var unknown = assertThrows(IllegalArgumentException.class, () -> McpCompactSurface.help(
          Map.of("action", "contracts", "ops", List.of("edt_bridge_status", "edt_unknown")), tools));
  assertTrue(unknown.getMessage().contains("edt_unknown"));
 }
 @Test public void helpAcceptsUnambiguousListAndBatchRequestsDirectly() {
  var tools = catalog();
  assertEquals(McpCompactSurface.help(
                  Map.of("action", "operations", "group", "inspect", "filter", "module", "limit", 2), tools),
          McpCompactSurface.help(Map.of("action", "list", "group", "inspect", "filter", "module", "limit", 2), tools));
  assertEquals(McpCompactSurface.help(
                  Map.of("action", "contracts", "ops", List.of("get_module_structure")), tools),
          McpCompactSurface.help(Map.of("action", "contract", "ops", List.of("get_module_structure")), tools));
  assertThrows(IllegalArgumentException.class, () -> McpCompactSurface.help(
          Map.of("action", "contract", "op", "get_module_structure", "ops", List.of("get_module_structure")), tools));
 }
 @Test public void correctionForUnknownOperationProvidesACallableReadOnlyRequest() {
  var tools = catalog();
  var failure = assertThrows(McpCompactSurface.HelpCorrection.class, () -> McpCompactSurface.help(
          Map.of("action", "contract", "op", "get_module_structur"), tools));
  assertEquals("edt.help", failure.nextCall().get("tool"));
  @SuppressWarnings("unchecked")
  var arguments = (Map<String,Object>) failure.nextCall().get("arguments");
  var corrected = McpCompactSurface.decode("edt.help", arguments, tools);
  assertEquals("get_module_structure", McpCompactSurface.help(corrected.arguments(), tools).get("op"));
 }
 @Test public void catalogNamesCanBeReusedAsOperationAndContractGroups() {
  var tools = catalog();
  var entries = (List<?>) McpCompactSurface.help(Map.of("action", "catalog"), tools).get("groups");
  for (Object entry : entries) {
   String name = (String) ((Map<?, ?>) entry).get("name");
   if ("edt.help".equals(name)) continue;
   var operations = McpCompactSurface.help(Map.of("action", "operations", "group", name), tools);
   assertEquals(McpCompactSurface.help(Map.of("action", "operations", "group", name.substring(4)), tools), operations);
   var rows = (List<?>) operations.get("operations");
   assertFalse(rows.isEmpty());
   String operation = (String) ((Map<?, ?>) rows.get(0)).get("op");
   assertEquals(name, McpCompactSurface.help(
           Map.of("action", "contract", "group", name, "op", operation), tools).get("entry"));
  }
 }
 @Test public void helpDoesNotRevealUnavailableCommands(){var restricted=List.of(tool("edt_bridge_status",true));assertEquals(2,McpCompactSurface.definitions(restricted).size());try{McpCompactSurface.help(Map.of("action","contract","op","create_metadata"),restricted);fail();}catch(IllegalArgumentException expected){}}
 @Test public void emptyPolicyDoesNotAdvertiseVirtualCapabilities(){assertTrue(McpCompactSurface.definitions(List.of()).isEmpty());}
 @Test public void mixedGroupNeverClaimsReadOnly(){var mixed=List.of(tool("edt_compare",true),tool("edt_merge_apply",false));var definition=McpCompactSurface.definitions(mixed).get(0);assertEquals(false,((Map<?,?>)definition.get("annotations")).get("readOnlyHint"));}

 @Test public void unclassifiedMixedControlUsesConservativeEditEntry() {
  Map<String,Object> worker = Map.of("name","agent_worker","description","Mixed worker control",
          "inputSchema",Map.of("type","object"),"_compact_read_only",false);
  var catalog = List.of(worker);
  var entry = McpCompactSurface.definitions(catalog).get(0);
  assertEquals("edt.edit",entry.get("name"));
  assertEquals(false,((Map<?,?>)entry.get("annotations")).get("readOnlyHint"));
  assertEquals("agent_worker",McpCompactSurface.decode("edt.edit",
          Map.of("op","agent_worker","args",Map.of("action","submit")),catalog).operation());
  try {
   McpCompactSurface.decode("edt.inspect",Map.of("op","agent_worker"),catalog);
   fail("Mixed worker control must not route through inspection");
  } catch (IllegalArgumentException expected) { }
 }
 @Test public void requestedPageSizeIsCappedAndMalformedLimitsStillRefuse() {
  var tools = new ArrayList<Map<String, Object>>();
  for (int i = 0; i < 80; i++) tools.add(tool("helper_" + i, true));
  var page = McpCompactSurface.help(Map.of("action", "operations", "offset", 3, "limit", Integer.MAX_VALUE), tools);
  assertEquals(50, ((List<?>) page.get("operations")).size());
  assertEquals(50, page.get("limit"));
  assertEquals(3, page.get("offset"));
  assertEquals(true, page.get("has_more"));
  for (Object limit : List.of(0, 51.5, "20", 1L + Integer.MAX_VALUE)) {
   assertThrows(IllegalArgumentException.class, () -> McpCompactSurface.help(
           Map.of("action", "operations", "limit", limit), tools));
  }
 }
 @Test public void routePrefersNativeForCodeAndData(){for(String intent:List.of("code","query","data"))assertEquals("native",McpRuntimeRouting.choose(Map.of("intent",intent),false).get("engine"));}
 @Test public void directUiHasPriorityWhenPythonAvailable(){assertEquals("testclient",McpRuntimeRouting.choose(Map.of("intent","ui","required_actions",List.of("open","input","wait")),true).get("engine"));}
 @Test public void unsupportedControlsOrMissingPythonUseVanessaPlan(){assertEquals("vanessa",McpRuntimeRouting.choose(Map.of("intent","ui","required_actions",List.of("choose_value")),true).get("engine"));assertEquals("vanessa",McpRuntimeRouting.choose(Map.of("intent","ui"),false).get("engine"));assertEquals("vanessa",McpRuntimeRouting.choose(Map.of("intent","scenario"),true).get("engine"));}
 @Test public void nativeCannotStandInForUiAcceptance(){assertEquals("unsupported",McpRuntimeRouting.choose(Map.of("intent","ui","engine","native"),true).get("state"));}
 @Test public void unknownOrRunningOperationBlocksAnyExecutorSwitch(){for(String state:List.of("outcome_unknown","running")){var r=McpRuntimeRouting.choose(Map.of("intent","ui","previous_state",state),true);assertEquals("blocked",r.get("state"));assertEquals(false,r.get("executor_switch_allowed"));assertFalse(r.containsKey("next_call"));}}
 @Test public void routeNeverLaunchesOrClaimsRuntimeReadiness(){var r=McpRuntimeRouting.choose(Map.of("intent","ui"),true);assertEquals("planned",r.get("state"));assertEquals(false,r.get("side_effects"));assertEquals(false,r.get("automatic_launch"));}

 @Test public void facadeDenyDoesNotExpandOrReplaceCanonicalAuthorization(){var cfg=McpHostConfig.defaults();cfg.setExposedToolsFilter("create_metadata,-edt.edit");var policy=new DefaultMcpToolExposurePolicy(cfg,n->false);assertTrue(policy.isExposed("create_metadata"));assertFalse(policy.isFacadeAllowed("edt.edit"));assertTrue(policy.isFacadeAllowed("edt.inspect"));assertFalse(policy.isExposed("delete_metadata"));}

 @Test public void plannerContractIsDiscoverableWithoutAdvertisingEverySchema(){var c=McpCompactSurface.help(Map.of("action","contract","group","run","op","route"),catalog());assertEquals("edt.run",c.get("entry"));assertTrue(c.toString().contains("required_actions"));}
 @Test public void explicitVanessaAndUnsupportedUiDoNotProbePython(){assertFalse(McpRuntimeRouting.usesPythonProbe(Map.of("intent","ui","engine","vanessa")));assertFalse(McpRuntimeRouting.usesPythonProbe(Map.of("intent","ui","required_actions",List.of("tree"))));assertTrue(McpRuntimeRouting.usesPythonProbe(Map.of("intent","ui")));}
 @Test public void prepareAliasPreservesCanonicalDispatcherAndExposure(){var tools=List.of(tool("edt_runtime_prepare",false));var args=Map.<String,Object>of("action","prepare","project","P");var r=McpCompactSurface.decode("edt.run",Map.of("op","prepare","args",args),tools);assertEquals("edt_runtime_prepare",r.operation());assertEquals(args,r.arguments());assertEquals("edt_runtime_prepare",McpCompactSurface.help(Map.of("action","contract","op","prepare"),tools).get("op"));try{McpCompactSurface.decode("edt.run",Map.of("op","prepare"),List.of());fail();}catch(IllegalArgumentException expected){}}
 @Test public void uiAliasUsesCanonicalContractWithoutExpandingCatalog(){var tools=List.of(tool("edt_ui_run",false));var args=Map.<String,Object>of("action","start","project","P");assertEquals("edt_ui_run",McpCompactSurface.decode("edt.run",Map.of("op","ui","args",args),tools).operation());assertEquals("edt.run",McpCompactSurface.help(Map.of("action","contract","op","ui"),tools).get("entry"));try{McpCompactSurface.decode("edt.run",Map.of("op","ui"),List.of());fail();}catch(IllegalArgumentException expected){}}
 @Test public void directObservationContractSeparatesVanessaDepthOptions(){var s=com.google.gson.JsonParser.parseString(new com.codepilot1c.core.tools.development.EdtFormStateTool().getParameterSchema()).getAsJsonObject();var rule=s.getAsJsonArray("allOf").get(0).getAsJsonObject();assertEquals("testclient",rule.getAsJsonObject("if").getAsJsonObject("properties").getAsJsonObject("transport").get("const").getAsString());assertTrue(rule.getAsJsonObject("then").getAsJsonObject("not").toString().contains("max_depth"));assertTrue(s.getAsJsonObject("properties").has("max_depth"));}
}

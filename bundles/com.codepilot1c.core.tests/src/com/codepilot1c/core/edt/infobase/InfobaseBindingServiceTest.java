// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.edt.infobase;
import com.google.gson.Gson;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;
import java.util.*;
import java.nio.file.*;
public class InfobaseBindingServiceTest {
 @Rule public TemporaryFolder temp=new TemporaryFolder();
 static final String UUID="11111111-1111-4111-8111-111111111111";
 Fake gateway;InfobaseBindingService service;Path root;
 class Fake implements InfobaseBindingService.Gateway {
  int binds;boolean fail,lie;Map<String,Object> state=new LinkedHashMap<>(Map.of("project","Project","project_path","D:/existing/project","context",List.of(List.of(true,"branch85")),"base_uuid",UUID,"base_name","Existing outside home","target_identity_sha256","target","owners",List.of(),"primary_uuid","","associated",false));
  public Map<String,Object> describe(String p,String id){if(!UUID.equals(id))throw new IllegalArgumentException("REGISTERED_BASE_NOT_FOUND");return new LinkedHashMap<>(state);}
  public List<Map<String,Object>> list(String f,int o,int l){return List.of(Map.of("base_uuid",UUID,"name","Existing"));}
  public Map<String,Object> bind(String p,String id,Map<String,Object> expected,boolean primary){binds++;state.put("associated",true);state.put("owners",List.of("Project"));if(primary)state.put("primary_uuid",UUID);if(fail)throw new IllegalStateException("simulated partial SDK failure");if(lie)state.put("context",List.of(List.of(true,"another-branch")));return new LinkedHashMap<>(state);}
 }
 @Before public void setup()throws Exception{gateway=new Fake();root=temp.newFolder().toPath().resolve("receipts");service=new InfobaseBindingService(gateway,root);}
 Map<String,Object> args(){return new LinkedHashMap<>(Map.of("project","Project","base_uuid",UUID));}
 Map<String,Object> planned()throws Exception{var a=args();a.put("expected_preview_sha256",service.preview(a).get("preview_sha256"));return a;}
 @Test public void previewDoesNotBindStartOrUpdate()throws Exception{var p=service.preview(args());assertEquals(0,gateway.binds);assertEquals(false,p.get("configuration_updated"));assertEquals(false,p.get("database_started"));assertEquals(true,p.get("credentials_preserved"));}
 @Test public void bindingOutsideHomeUsesRegisteredUuidAndPreservesData()throws Exception{var r=service.apply(planned());assertEquals(true,r.get("binding_verified"));assertEquals(false,r.get("configuration_updated"));assertEquals(false,r.get("database_started"));assertEquals(1,gateway.binds);}
 @Test public void sameReceiptReturnsDurableResultWithoutRebinding()throws Exception{var a=planned();var first=service.apply(a);var restarted=new InfobaseBindingService(gateway,root);assertEquals(first,restarted.apply(a));assertEquals(1,gateway.binds);}
 @Test public void staleBranchContextNeverBinds()throws Exception{var a=planned();gateway.state.put("context",List.of(List.of(true,"branch83")));try{service.apply(a);fail();}catch(IllegalStateException expected){}assertEquals(0,gateway.binds);}
 @Test public void staleUuidTargetNeverBinds()throws Exception{var a=planned();gateway.state.put("target_identity_sha256","other-target");try{service.apply(a);fail();}catch(IllegalStateException expected){}assertEquals(0,gateway.binds);}
 @Test public void anotherProjectOwnerIsPreserved()throws Exception{gateway.state.put("owners",List.of("Other"));try{service.preview(args());fail();}catch(IllegalStateException expected){}assertEquals(0,gateway.binds);}
 @Test public void differentPrimaryRequiresExplicitReplacement()throws Exception{gateway.state.put("primary_uuid","other");try{service.preview(args());fail();}catch(IllegalStateException expected){}var a=args();a.put("replace_primary",true);a.put("expected_preview_sha256",service.preview(a).get("preview_sha256"));assertEquals(true,service.apply(a).get("binding_verified"));}
 @Test public void nonPrimaryAssociationPreservesExistingPrimary()throws Exception{gateway.state.put("primary_uuid","other");var a=args();a.put("set_primary",false);a.put("expected_preview_sha256",service.preview(a).get("preview_sha256"));assertEquals(true,service.apply(a).get("binding_verified"));assertEquals("other",gateway.state.get("primary_uuid"));}
 @Test public void unknownPartialBindingNeverReplays()throws Exception{var a=planned();gateway.fail=true;assertEquals(true,service.apply(a).get("outcome_unknown"));gateway.fail=false;assertEquals(true,service.apply(a).get("outcome_unknown"));assertEquals(1,gateway.binds);}
 @Test public void unverifiedSdkResultCannotClaimSuccess()throws Exception{var a=planned();gateway.lie=true;assertEquals(true,service.apply(a).get("outcome_unknown"));assertEquals(1,gateway.binds);}
 @Test public void arbitraryPathAndUnregisteredUuidCannotBecomeBinding()throws Exception{var a=args();a.put("base_uuid","22222222-2222-4222-8222-222222222222");try{service.preview(a);fail();}catch(IllegalArgumentException expected){}a.put("base_uuid","D:/some/database");try{service.preview(a);fail();}catch(IllegalArgumentException expected){}assertEquals(0,gateway.binds);}
 @Test public void changedArgumentsCannotReuseAnotherReceipt()throws Exception{var a=planned();service.apply(a);a.put("set_primary",false);try{service.apply(a);fail();}catch(IllegalStateException expected){}assertEquals(1,gateway.binds);}
 @Test public void detachedProjectRequiresAFreshConfirmation() throws Exception {
  var unbound = new LinkedHashMap<>(gateway.state);
  var original = planned();
  var originalResult = service.apply(original);
  gateway.state = new LinkedHashMap<>(unbound);
  service = new InfobaseBindingService(gateway, root);
  assertEquals(originalResult, service.apply(original));
  assertEquals(1, gateway.binds);
  assertEquals(false, gateway.state.get("associated"));

  for (int recovery = 2; recovery <= 3; recovery++) {
   var next = planned();
   assertNotEquals(original.get("expected_preview_sha256"), next.get("expected_preview_sha256"));
   assertEquals(true, service.apply(next).get("binding_verified"));
   assertEquals(recovery, gateway.binds);
   assertEquals(true, gateway.state.get("associated"));
   gateway.state = new LinkedHashMap<>(unbound);
  }
 }

 @Test public void uncertainRecoveryIsNotRepeatedByAFreshPreview() throws Exception {
  var unbound = new LinkedHashMap<>(gateway.state);
  service.apply(planned());
  gateway.state = new LinkedHashMap<>(unbound);
  var recovery = planned();
  gateway.fail = true;
  assertEquals(true, service.apply(recovery).get("outcome_unknown"));
  gateway.fail = false;
  gateway.state = new LinkedHashMap<>(unbound);
  service = new InfobaseBindingService(gateway, root);
  assertEquals(recovery, planned());
  assertEquals(true, service.apply(recovery).get("outcome_unknown"));
  assertEquals(2, gateway.binds);
 }

 @Test public void boundAssociationKeepsItsStableConfirmation() throws Exception {
  service.apply(planned());
  var bound = planned();
  service.apply(bound);
  assertEquals(bound, planned());
 }

 @Test public void interruptedClaimSurvivesRestartWithoutRebinding() throws Exception {
  var request = args();
  var preview = service.preview(request);
  String hash = (String) preview.get("preview_sha256");
  request.put("expected_preview_sha256", hash);
  var claim = Map.of("request", preview.get("request"), "before", preview.get("before"), "state", "claimed");
  Files.createDirectories(root);
  Path receipt = root.resolve(hash + ".json");
  String persistedClaim = new Gson().toJson(claim);
  Files.writeString(receipt, persistedClaim);

  var restarted = new InfobaseBindingService(gateway, root);
  var result = restarted.apply(request);
  assertEquals("outcome_unknown", result.get("state"));
  assertEquals(true, result.get("terminal"));
  assertEquals("inspect_original_binding_operation", result.get("reason"));
  assertEquals(0, gateway.binds);
  assertEquals(persistedClaim, Files.readString(receipt));
 }

 @Test public void emptyReceiptNeverReplaysTheRequest() throws Exception {
  var request = planned();
  Files.createDirectories(root);
  Path receipt = root.resolve(request.get("expected_preview_sha256") + ".json");
  Files.writeString(receipt, "null");

  var error = assertThrows(IllegalStateException.class, () -> service.apply(request));
  assertEquals("Binding receipt is empty", error.getMessage());
  assertEquals(0, gateway.binds);
  assertEquals("null", Files.readString(receipt));
 }

 @Test public void nonCanonicalUuidIsRejectedBeforeGatewayLookup() {
  var request = args();
  request.put("base_uuid", "AAAAAAAA-1111-4111-8111-111111111111");
  var error = assertThrows(IllegalArgumentException.class, () -> service.preview(request));
  assertEquals("Canonical base_uuid required", error.getMessage());
  assertEquals(0, gateway.binds);
 }
}

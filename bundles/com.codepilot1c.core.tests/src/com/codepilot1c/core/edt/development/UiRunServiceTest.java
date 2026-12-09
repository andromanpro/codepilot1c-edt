// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.edt.development;
import org.junit.*;import org.junit.rules.TemporaryFolder;import static org.junit.Assert.*;import java.util.*;import java.nio.file.*;import java.util.concurrent.*;
public class UiRunServiceTest {
 @Rule public TemporaryFolder tmp=new TemporaryFolder();static final String UUID_="11111111-1111-4111-8111-111111111111";
 class Fake implements UiRunService.Backend {
  int prepares,submits,cleans,captures,reviewedClosures;boolean missingReceipt,collectionFailed,prepUnknown,ready=true,passed=true,unknown,submitThrows,cleanupFails,initialMismatch,sessionCloseFails,reviewCloseFails;String plan="a",driver="direct";CountDownLatch entered=new CountDownLatch(1),gate=new CountDownLatch(0);String prep;Map<String,Object> initialTiming,submitted;List<Map<String,Object>> primaryArtifacts=List.of();
  public Map<String,Object> prepare(Map<String,Object>a,String key)throws Exception{prepares++;entered.countDown();gate.await(3,TimeUnit.SECONDS);prep="prep-"+TaskSessionService.fingerprint(List.of(a.get("project"),key));return Map.of("preparation_id",prep,"ready",ready,"state",prepUnknown?"outcome_unknown":ready?"ready":"needs_update");}
  public Map<String,Object> client(String p){return Map.of("client_id","client","driver",driver,"startup_timeline",Map.of("elapsed_ms",12000,"slow_start",true));}
  public String openSession(String p,String c,String r){return "task-"+java.util.UUID.nameUUIDFromBytes((p+"\0"+r).getBytes(java.nio.charset.StandardCharsets.UTF_8));}
  public Map<String,Object> observe(String s,String c,Map<String,Object> timing){initialTiming=timing;return Map.of("success",true,"snapshot_id","snapshot","window",Map.of("title",initialMismatch?"Other":"Fixture","form_name","Document.Purchase.Form.Object"));}
  public Map<String,Object> submit(String s,String c,Map<String,Object>a){submits++;submitted=Map.copyOf(a);if(submitThrows)throw new IllegalStateException("unknown");return Map.of("operation_id","op");}
  public Map<String,Object> collect(String s,String c,Map<String,Object>a){var result=new LinkedHashMap<String,Object>(Map.of("success",passed,"postcondition_verified",passed,"outcome_unknown",unknown,"results",List.of(Map.of("success",passed,"postcondition_verified",passed,"step_index",0,"values",Map.of("Name","saved value")))));if(collectionFailed)result.put("task_collection_verified",false);if(!primaryArtifacts.isEmpty())result.put("artifacts",primaryArtifacts);return result;}
  public List<Map<String,Object>> capture(String c){captures++;return List.of(Map.of("image_path","owned.png","blank",false));}
  public Map<String,Object> cleanupPlan(String p){if(missingReceipt)throw new IllegalStateException("missing original receipt");return Map.of("plan_sha256",plan,"resources",List.of("owned-client"));}
  public Map<String,Object> cleanup(String p,String expected){assertEquals(plan,expected);cleans++;if(cleanupFails)throw new IllegalStateException("changed");return Map.of("cleaned",true,"business_data_removed",false);}
  public boolean closeSession(String s,String c){return !sessionCloseFails;}
  public boolean closeReviewedSession(String s,String c,String r,String sha,String note,Map<String,Object> settled){reviewedClosures++;if(reviewCloseFails)throw new IllegalStateException("Original operation remains pending");return true;}
  int webStarts;
  public Map<String,Object> runWeb(Path root,Map<String,Object> request,UiRunService.WebProgress progress,
    com.codepilot1c.runtime.agent.CancellationToken cancellation)throws Exception {
   webStarts++;
   progress.update("web_bound",Map.of("application_id","web-app"));
   progress.update("web_process",Map.of("pid",42,"started_at","1970-01-01T00:00:00Z"));
   progress.update("web_dispatch",Map.of());
   entered.countDown();
   try {
    gate.await(3,TimeUnit.SECONDS);
    if(cancellation.isCancelled())throw new CancellationException("fixture");
    return Map.of("success",passed,"browser_closed",true,"children_stopped",true,
      "verified_steps",passed?1:0,"stage",passed?"completed":"postcondition_failed",
      "steps",List.of(Map.of("verified",passed,"observed",Map.of("message","Fixture"))));
   } finally {
    progress.update("web_cleanup",Map.of("cleaned",true));
   }
  }
 }
 Path root;Fake fake;UiRunService service;
 @Before public void init()throws Exception{root=tmp.newFolder().toPath();fake=new Fake();service=new UiRunService(root,fake);}
 Map<String,Object> args(){return new LinkedHashMap<>(Map.of("project","P","base_uuid",UUID_,"idempotency_key","one","steps",List.of(Map.of("action","wait","expected_window","Fixture","expect",Map.of("window","Fixture")))));}
 Map<String,Object> done(String id)throws Exception{for(int i=0;i<500;i++){var s=service.status(id);if(Boolean.TRUE.equals(s.get("terminal")))return s;Thread.sleep(10);}throw new AssertionError("UI run did not finish");}
 Map<String,Object> run(Map<String,Object>a)throws Exception{return done((String)service.start(a).get("ui_run_id"));}
 @Test public void oneRunPreparesExecutesVerifiesAndCleansOwnClient()throws Exception{var r=run(args());assertEquals("completed",r.get("state"));assertEquals(true,r.get("test_passed"));assertEquals(true,r.get("cleanup_verified"));assertEquals(1,fake.submits);assertEquals(1,fake.cleans);assertEquals(0,fake.captures);assertFalse(r.containsKey("details"));assertEquals("edt_ui_run",TaskSessionService.object(r.get("summary")).get("details_tool"));assertTrue(service.details((String)r.get("ui_run_id")).containsKey("details"));}
 @Test public void sameKeyReturnsHistoricalResultWithoutReplaying()throws Exception{var a=args();var first=run(a);var again=service.start(a);assertEquals(first.get("ui_run_id"),again.get("ui_run_id"));assertEquals(1,fake.submits);assertEquals(true,again.get("historical_result"));}
 @Test public void changedArgumentsCannotReuseTheKey()throws Exception{run(args());var a=args();a.put("capture","final");assertThrows(IllegalStateException.class,()->service.start(a));assertEquals(1,fake.submits);}
 @Test public void invalidLaterStepBlocksBeforeAnyPreparation()throws Exception{var a=args();a.put("steps",List.of(Map.of("action","wait","expected_window","Fixture"),Map.of("action","command","expected_window","Fixture","element","Save")));assertThrows(IllegalArgumentException.class,()->service.start(a));assertEquals(0,fake.prepares);}
 @Test public void blockedPreparationNeverSendsActions()throws Exception{fake.ready=false;var r=run(args());assertEquals("blocked",r.get("state"));assertEquals(false,r.get("test_passed"));assertEquals(0,fake.submits);assertEquals(1,fake.cleans);}
 @Test public void changedInitialWindowBlocksBeforeSubmit()throws Exception{fake.initialMismatch=true;var r=run(args());assertEquals("failed",r.get("state"));assertEquals(0,fake.submits);assertEquals(1,fake.captures);assertEquals(true,r.get("cleanup_verified"));}
 @Test public void failedPostconditionDoesNotBecomeAJobSuccess()throws Exception{fake.passed=false;var r=run(args());assertEquals(false,r.get("test_passed"));assertEquals("failed",r.get("state"));assertEquals(1,fake.submits);assertEquals(1,fake.captures);assertEquals(true,r.get("cleanup_verified"));}
 @Test public void unknownOutcomeCannotBeBypassedByNewKeyEvenAfterCleanup()throws Exception{fake.unknown=true;fake.passed=false;var r=run(args());assertEquals("outcome_unknown",r.get("state"));assertEquals(true,r.get("cleanup_verified"));var a=args();a.put("idempotency_key","new");assertThrows(IllegalStateException.class,()->service.start(a));assertEquals(1,fake.submits);}
 @Test public void reviewedUnknownOutcomeClosesTheStoppedClientSessionWithoutPassingTheTest()throws Exception{
  fake.unknown=true;fake.passed=false;fake.sessionCloseFails=true;
  var result=run(args());String id=(String)result.get("ui_run_id");
  assertEquals(false,result.get("session_closed"));
  var original=service.details(id).get("details");var preview=service.reviewPreview(id);
  var reviewed=service.review(id,(String)preview.get("receipt_sha256"),"The original client is closed and the independently checked business result is recorded.");
  assertEquals(true,reviewed.get("session_closed"));assertEquals(true,reviewed.get("outcome_reviewed"));
  assertEquals(true,reviewed.get("outcome_unknown"));assertEquals(false,reviewed.get("test_passed"));
  assertEquals(original,service.details(id).get("details"));assertEquals(1,fake.reviewedClosures);assertEquals(1,fake.submits);
 }
 @Test public void staleOrEmptyReviewDoesNotCloseTheOriginalSession()throws Exception{
  fake.unknown=true;fake.passed=false;fake.sessionCloseFails=true;String id=(String)run(args()).get("ui_run_id");
  var preview=service.reviewPreview(id);
  assertThrows(IllegalStateException.class,()->service.review(id,"b".repeat(64),"checked"));
  assertThrows(IllegalArgumentException.class,()->service.review(id,(String)preview.get("receipt_sha256"),""));
  assertEquals(0,fake.reviewedClosures);assertFalse(Boolean.TRUE.equals(service.status(id).get("outcome_reviewed")));
 }
 @Test public void failedReviewedClosureKeepsTheOutcomeUnreviewed()throws Exception{
  fake.unknown=true;fake.passed=false;fake.sessionCloseFails=true;fake.reviewCloseFails=true;
  String id=(String)run(args()).get("ui_run_id");var preview=service.reviewPreview(id);
  assertThrows(IllegalStateException.class,()->service.review(id,(String)preview.get("receipt_sha256"),"checked"));
  assertEquals(false,service.status(id).get("session_closed"));assertFalse(Boolean.TRUE.equals(service.status(id).get("outcome_reviewed")));
 }
 @Test public void lostSubmissionReceiptIsNeverReplayed()throws Exception{fake.submitThrows=true;var r=run(args());assertEquals(true,r.get("outcome_unknown"));service.start(args());assertEquals(1,fake.submits);}
 @Test public void optionalFinalCaptureAndFullDetailsSurviveCleanup()throws Exception{var a=args();a.put("capture","final");var r=run(a);assertEquals(1,fake.captures);assertEquals(1,((List<?>)r.get("artifacts")).size());assertEquals("saved value",((Map<?,?>)((Map<?,?>)((List<?>)((Map<?,?>)service.details((String)r.get("ui_run_id")).get("details")).get("results")).get(0)).get("values")).get("Name"));}
 @Test public void manualCleanupUsesActualPreparationInventoryAndStaleHashBlocks()throws Exception{var a=args();a.put("auto_cleanup",false);var r=run(a);String id=(String)r.get("ui_run_id");assertEquals(0,fake.cleans);var plan=service.cleanupPreview(id);String stale=(String)plan.get("plan_sha256");fake.plan="changed";assertThrows(IllegalStateException.class,()->service.cleanup(id,stale));assertEquals(0,fake.cleans);plan=service.cleanupPreview(id);assertEquals(true,service.cleanup(id,(String)plan.get("plan_sha256")).get("cleanup_verified"));}
 @Test public void cleanupFailureIsReportedAndCanBeRetriedWithoutActions()throws Exception{fake.cleanupFails=true;var r=run(args());assertEquals(true,r.get("test_passed"));assertEquals(false,r.get("cleanup_verified"));fake.cleanupFails=false;String id=(String)r.get("ui_run_id");var p=service.cleanupPreview(id);service.cleanup(id,(String)p.get("plan_sha256"));assertEquals(1,fake.submits);}
 @Test public void concurrentSameKeyCannotLaunchTwice()throws Exception{fake.gate=new CountDownLatch(1);String id=(String)service.start(args()).get("ui_run_id");assertTrue(fake.entered.await(3,TimeUnit.SECONDS));assertEquals(id,service.start(args()).get("ui_run_id"));assertThrows(IllegalStateException.class,()->service.cleanupPreview(id));fake.gate.countDown();done(id);assertEquals(1,fake.prepares);}
 @Test public void interruptedRunCanBeReviewedAfterVerifiedCleanup()throws Exception{
  String id="ui-"+"a".repeat(64);
  Files.writeString(root.resolve(id+".json"),new com.google.gson.Gson().toJson(Map.of(
    "ui_run_id",id,"project","P","terminal",false,"state","waiting_for_result",
    "preparation_id","original-preparation","test_passed",false)));
  assertEquals(true,service.status(id).get("outcome_unknown"));
  assertThrows(IllegalStateException.class,()->service.reviewPreview(id));
  assertThrows(IllegalStateException.class,()->service.start(args()));
  var plan=service.cleanupPreview(id);
  fake.cleanupFails=true;
  assertEquals(false,service.cleanup(id,(String)plan.get("plan_sha256")).get("cleanup_verified"));
  assertThrows(IllegalStateException.class,()->service.reviewPreview(id));
  assertThrows(IllegalStateException.class,()->service.start(args()));
  fake.cleanupFails=false;
  plan=service.cleanupPreview(id);
  assertEquals(true,service.cleanup(id,(String)plan.get("plan_sha256")).get("cleanup_verified"));
  var saved=service.details(id);
  assertEquals(true,saved.get("terminal"));
  assertEquals(true,saved.get("outcome_unknown"));
  assertEquals(false,saved.get("test_passed"));
  assertThrows(IllegalStateException.class,()->service.start(args()));
  var review=service.reviewPreview(id);
  assertEquals(true,service.review(id,(String)review.get("receipt_sha256"),"Saved state checked").get("outcome_reviewed"));
  assertEquals(0,fake.submits);
  assertEquals(true,run(args()).get("test_passed"));
  assertEquals(1,fake.submits);
 }
 @Test public void restartReceiptNeverStartsBackend()throws Exception{String id="ui-"+"a".repeat(64);Files.writeString(root.resolve(id+".json"),new com.google.gson.Gson().toJson(Map.of("ui_run_id",id,"terminal",false,"state","dispatching")));assertEquals("outcome_unknown",service.status(id).get("state"));assertEquals(0,fake.prepares);}
 @Test public void arbitraryEndpointOrImplicitDatabaseUpdateAreRejected()throws Exception{for(String field:List.of("endpoint","update_db","native_path","client_id")){var a=args();a.put(field,"unsafe");assertThrows(IllegalArgumentException.class,()->service.start(a));}assertEquals(0,fake.prepares);}
 @Test public void unknownStartupRemainsUnknownEvenAfterOwnedCleanup()throws Exception{fake.ready=false;fake.prepUnknown=true;var r=run(args());assertEquals("outcome_unknown",r.get("state"));assertEquals(true,r.get("outcome_unknown"));assertEquals(true,r.get("cleanup_verified"));var a=args();a.put("idempotency_key","replacement");assertThrows(IllegalStateException.class,()->service.start(a));assertEquals(0,fake.submits);}
 @Test public void slowMapWaitRequiresAndAcceptsAnExplicitRunBudget()throws Exception{var a=args();a.put("steps",List.of(Map.of("action","wait","expected_window","Fixture","wait_timeout_ms",60000)));assertThrows(IllegalArgumentException.class,()->service.start(a));assertEquals(0,fake.prepares);a.put("operation_timeout_s",90);var r=run(a);assertEquals(true,r.get("test_passed"));assertEquals(90,((Number)TaskSessionService.object(r.get("timing_config")).get("operation_timeout_s")).intValue());assertEquals(90,((Number)fake.initialTiming.get("operation_timeout_s")).intValue());}
 @Test public void missingOriginalPreparationReceiptDoesNotClaimCleanup()throws Exception{fake.missingReceipt=true;var r=run(args());assertEquals(true,r.get("test_passed"));assertEquals(false,r.get("cleanup_verified"));assertEquals(0,fake.cleans);assertThrows(IllegalStateException.class,()->service.cleanupPreview((String)r.get("ui_run_id")));}
 @Test public void collectionFailureRetainsFullResultWithoutPassingTheRun()throws Exception{fake.collectionFailed=true;var r=run(args());assertEquals("failed",r.get("state"));assertEquals(false,r.get("test_passed"));assertEquals(true,r.get("cleanup_verified"));var full=TaskSessionService.object(service.details((String)r.get("ui_run_id")).get("details"));assertEquals(true,full.get("success"));assertEquals(false,full.get("task_collection_verified"));assertTrue(full.containsKey("results"));}

 Map<String,Object> testpilotArgs(){var a=args();a.put("driver","testpilot");a.put("steps",List.of(Map.of("action","wait","expected_form","Document.Purchase.Form.Object","expect",Map.of("form","Document.Purchase.Form.Object"))));return a;}
 @Test public void testpilotFormIdentityAndDriverReachTheOriginalJournal()throws Exception{fake.driver="testpilot";var result=run(testpilotArgs());assertEquals(true,result.get("test_passed"));assertEquals("testpilot",result.get("driver"));assertEquals("testpilot",fake.submitted.get("driver"));assertEquals("Document.Purchase.Form.Object",fake.submitted.get("expected_form"));assertFalse(fake.submitted.containsKey("expected_window"));assertEquals(1,fake.cleans);}
 @Test public void mismatchedPreparedDriverNeverDispatchesTheAssignedBatch()throws Exception{var result=run(testpilotArgs());assertEquals(false,result.get("test_passed"));assertEquals(0,fake.submits);assertEquals(true,result.get("cleanup_verified"));}
 @Test public void intermediateTestpilotArtifactsSurviveFinalCaptureAndCleanup()throws Exception{fake.driver="testpilot";fake.primaryArtifacts=List.of(Map.of("path","print.png","sha256","a".repeat(64)));var a=testpilotArgs();a.put("capture","final");var result=run(a);assertEquals(true,result.get("test_passed"));assertEquals(2,((List<?>)result.get("artifacts")).size());assertEquals(1,fake.cleans);}
 @Test public void testpilotCancellationWaitsForPreparationCleanupBeforeReturning()throws Exception{fake.driver="testpilot";fake.gate=new CountDownLatch(1);String id=(String)service.start(testpilotArgs()).get("ui_run_id");assertTrue(fake.entered.await(3,TimeUnit.SECONDS));try{service.cancel(id);assertFalse(Boolean.TRUE.equals(service.status(id).get("terminal")));assertEquals(0,fake.cleans);}finally{fake.gate.countDown();}var result=done(id);assertEquals("cancelled",result.get("state"));assertEquals(true,result.get("cleanup_verified"));assertEquals(0,fake.submits);}
 Map<String,Object> webArgs(){
  var a=args();
  a.put("driver","web");
  a.put("expected_binding","a".repeat(64));
  a.put("steps",List.of(Map.of("action","observe","expect",Map.of("message","Fixture"))));
  return a;
 }
 @Test public void webRunRetainsStructuredEvidenceAndSameKeyNeverReplays()throws Exception {
  var result=run(webArgs());
  assertEquals("web",result.get("driver"));
  assertEquals(true,result.get("test_passed"));
  assertEquals(true,result.get("cleanup_verified"));
  assertEquals("web-app",result.get("application_id"));
  var details=obj(service.details((String)result.get("ui_run_id")).get("details"));
  assertEquals("Fixture",obj(obj(((List<?>)details.get("steps")).get(0)).get("observed")).get("message"));
  service.start(webArgs());
  assertEquals(1,fake.webStarts);
  assertEquals(0,fake.prepares);
 }
 @Test public void webWrongPostconditionKeepsObservedFailure()throws Exception {
  fake.passed=false;
  var result=run(webArgs());
  assertEquals("failed",result.get("state"));
  assertEquals(false,result.get("outcome_unknown"));
  assertEquals(true,result.get("cleanup_verified"));
 }
 @Test public void webCancellationAfterDispatchKeepsUnknownOutcomeAndBlocksAnotherKey()throws Exception {
  fake.gate=new CountDownLatch(1);
  String id=(String)service.start(webArgs()).get("ui_run_id");
  assertTrue(fake.entered.await(3,TimeUnit.SECONDS));
  try {
   assertEquals(true,service.cancel(id).get("cancellation_requested"));
   assertFalse(Boolean.TRUE.equals(service.status(id).get("terminal")));
  } finally {
   fake.gate.countDown();
  }
  var result=done(id);
  assertEquals("cancelled",result.get("state"));
  assertEquals(true,result.get("outcome_unknown"));
  assertEquals(true,result.get("cleanup_verified"));
  var next=webArgs();next.put("idempotency_key","other");
  assertThrows(IllegalStateException.class,()->service.start(next));
  assertEquals(1,fake.webStarts);
 }
 @Test public void webRequiresBindingAndRejectsEndpointOrLoginOverride()throws Exception {
  var missing=webArgs();missing.remove("expected_binding");
  assertThrows(IllegalArgumentException.class,()->service.start(missing));
  for(String field:List.of("publication_url","password","browser_executable")) {
   var invalid=webArgs();invalid.put(field,"override");
   assertThrows(IllegalArgumentException.class,()->service.start(invalid));
  }
  assertEquals(0,fake.webStarts);
  var schema=com.google.gson.JsonParser.parseString(new com.codepilot1c.core.tools.development.EdtUiRunTool()
    .getParameterSchema()).getAsJsonObject();
  assertTrue(schema.getAsJsonObject("properties").getAsJsonObject("driver").getAsJsonArray("enum").toString().contains("web"));
 }
 @Test public void interruptedWebRunCleansItsRecordedResourcesAndKeepsTheOriginalOutcome() throws Exception {
  String id = "ui-" + "a".repeat(64);
  String directoryName = "web-runner-" + java.util.UUID.randomUUID();
  Path runner = Files.createDirectory(root.resolve(directoryName));
  Files.writeString(runner.resolve("web_scenario.py"), "# fixture");
  Files.writeString(runner.resolve("web_observation.js"), "/* fixture */");
  Files.writeString(root.resolve(id + ".json"), new com.google.gson.Gson().toJson(Map.of(
    "ui_run_id", id, "project", "P", "driver", "web", "terminal", false, "cleanup_verified", false,
    "state", "dispatching", "web_runner_directory", directoryName, "web_dispatched", true,
    "web_process", Map.of("pid", Integer.MAX_VALUE, "started_at", "1970-01-01T00:00:00Z",
      "containment", "windows_job"))));

  var preview = service.cleanupPreview(id);
  assertEquals(true, obj(preview.get("preparation_plan")).get("directory_present"));
  var result = service.cleanup(id, (String) preview.get("plan_sha256"));
  assertEquals(true, result.get("cleanup_verified"));
  assertEquals(true, result.get("terminal"));
  assertEquals(true, result.get("outcome_unknown"));
  assertFalse(Files.exists(runner));
  assertEquals(0, fake.webStarts);
 }

 @Test public void oldInterruptedWebReceiptWithoutResourceProofRemainsUnverified() throws Exception {
  String id = "ui-" + "b".repeat(64);
  Files.writeString(root.resolve(id + ".json"), new com.google.gson.Gson().toJson(Map.of(
    "ui_run_id", id, "project", "P", "driver", "web", "terminal", false, "cleanup_verified", false,
    "state", "dispatching", "web_process", Map.of("pid", Integer.MAX_VALUE,
      "started_at", "1970-01-01T00:00:00Z", "containment", "windows_job"))));
  var preview = service.cleanupPreview(id);
  var result = service.cleanup(id, (String) preview.get("plan_sha256"));
  assertEquals(false, result.get("cleanup_verified"));
  assertEquals(0, fake.webStarts);
 }

 private static Map<String,Object> obj(Object value){return TaskSessionService.object(value);}
}

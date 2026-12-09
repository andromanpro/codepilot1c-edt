// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.edt.development;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import com.google.gson.*;
import com.codepilot1c.core.tools.workspace.BackgroundJobRegistry;
import com.codepilot1c.runtime.agent.CancellationSource;
import com.codepilot1c.runtime.agent.CancellationToken;
/** One durable UI attempt; retries observe the receipt and never rerun a mutation. */
public final class UiRunService {
 @FunctionalInterface
 public interface WebProgress {
  void update(String stage, Map<String,Object> evidence)throws Exception;
 }
 public interface Backend {
  default Map<String,Object> runWeb(Path root, Map<String,Object> request, WebProgress progress,
    CancellationToken token)throws Exception {
   throw new IllegalStateException("Web UI runner unavailable");
  }
  Map<String,Object> prepare(Map<String,Object> request,String key)throws Exception;
  default Map<String,Object> prepare(Map<String,Object> request,String key,CancellationToken token)throws Exception{return prepare(request,key);}
  Map<String,Object> client(String preparation)throws Exception;
  default Map<String,Object> preparationProgress(String preparation)throws Exception{return Map.of();}
  String openSession(String project,String client,String run)throws Exception;
  Map<String,Object> observe(String session,String client,Map<String,Object> timing)throws Exception;
  default Map<String,Object> observe(String session,String client,Map<String,Object> timing,CancellationToken token)throws Exception{return observe(session,client,timing);}
  Map<String,Object> submit(String session,String client,Map<String,Object> action)throws Exception;
  Map<String,Object> collect(String session,String client,Map<String,Object> submitted)throws Exception;
  default Map<String,Object> collect(String session,String client,Map<String,Object> submitted,CancellationToken token)throws Exception{return collect(session,client,submitted);}
  List<Map<String,Object>> capture(String client)throws Exception;
  Map<String,Object> cleanupPlan(String preparation)throws Exception;
  Map<String,Object> cleanup(String preparation,String expected)throws Exception;
  boolean closeSession(String session,String client)throws Exception;
  default boolean closeReviewedSession(String session,String client,String run,String receiptSha,String verifiedOutcome,
    Map<String,Object> settledAction)throws Exception{
   throw new IllegalStateException("Reviewed session closure is unavailable");
  }
 }
 private static final Gson JSON=new GsonBuilder().serializeNulls().setObjectToNumberStrategy(ToNumberPolicy.BIG_DECIMAL).create();
 private static final Object CLAIM=new Object();private static final Map<String,Object> LOCKS=new ConcurrentHashMap<>();private static final Set<String> ACTIVE=ConcurrentHashMap.newKeySet();
 private static final Map<String,CancellationSource> CANCELLATIONS=new ConcurrentHashMap<>();
 private final Path root;private final Backend backend;
 public UiRunService(Path root,Backend backend)throws Exception{this.root=root.toAbsolutePath().normalize();this.backend=backend;Files.createDirectories(this.root);checkRoot();}
 public static UiRunService workspace()throws Exception{return new UiRunService(org.eclipse.core.resources.ResourcesPlugin.getWorkspace().getRoot().getLocation().toFile().toPath().resolve(".metadata/.plugins/com.codepilot1c.core/ui-runs"),new UiRunBackend());}
 private void checkRoot()throws Exception{if(!root.toRealPath().equals(root)||Files.isSymbolicLink(root))throw new IllegalStateException("UI run storage moved");}
 private Object lock(String id){return LOCKS.computeIfAbsent(root+":"+id,k->new Object());}private String key(String id){return root+":"+id;}
 private Path file(String id)throws Exception{checkRoot();if(id==null||!id.matches("ui-[a-f0-9]{64}"))throw new IllegalArgumentException("Invalid ui_run_id");return root.resolve(id+".json");}
 @SuppressWarnings("unchecked") private Map<String,Object> read(String id)throws Exception{Path f=file(id);if(!Files.isRegularFile(f,LinkOption.NOFOLLOW_LINKS)||Files.size(f)>2*1024*1024)throw new IllegalStateException("UI run receipt unavailable");var d=JSON.fromJson(Files.readString(f),LinkedHashMap.class);if(!id.equals(d.get("ui_run_id")))throw new IllegalStateException("UI receipt identity changed");return d;}
 private void write(Map<String,Object>d)throws Exception{synchronized(lock((String)d.get("ui_run_id"))){Path f=file((String)d.get("ui_run_id"));var cancellation=CANCELLATIONS.get(key((String)d.get("ui_run_id")));if(cancellation!=null&&cancellation.isCancelled())d.put("cancellation_requested",true);if(Files.isSymbolicLink(f))throw new IllegalStateException("Linked UI receipt");byte[] data=JSON.toJson(d).getBytes(StandardCharsets.UTF_8);if(data.length>2*1024*1024)throw new IllegalStateException("UI receipt capacity exceeded");Path t=Files.createTempFile(root,"ui-",".tmp");try{Files.write(t,data);Files.move(t,f,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);}finally{Files.deleteIfExists(t);}}}
 private static Map<String,Object> obj(Object o){return TaskSessionService.object(o);}
 private static String required(Map<String,Object>a,String k){if(!(a.get(k) instanceof String s)||s.isBlank()||s.length()>256)throw new IllegalArgumentException(k+" required (max256)");return s;}
 @SuppressWarnings("unchecked") private static List<Map<String,Object>> steps(Map<String,Object>a){return (List<Map<String,Object>>)a.get("steps");}
 public static Map<String,Object> validate(Map<String,Object>a){
  if ("web".equals(a.get("driver"))) return validateWeb(a);
  if(!Set.of("project","base_uuid","idempotency_key","steps","client_kind","readiness_timeout_s","capture","auto_cleanup","operation_timeout_s","driver","extension_project","expected_delivery","test_user").containsAll(a.keySet()))throw new IllegalArgumentException("Unsupported UI run field");
  TestClientDelivery.read(a);
  TestClientAccess.requestedUser(a);
  String driver=TestPilotActionContract.driver(a);
  required(a,"project");required(a,"idempotency_key");String uuid=required(a,"base_uuid");if(!UUID.fromString(uuid).toString().equals(uuid))throw new IllegalArgumentException("Canonical base_uuid required");DirectClientStartup.kind(a);DirectClientStartup.timeout(a);
  if(!Set.of("none","final","on_failure","final_and_failure").contains(a.getOrDefault("capture","on_failure")))throw new IllegalArgumentException("Invalid capture mode");if(a.containsKey("auto_cleanup")&&!(a.get("auto_cleanup") instanceof Boolean))throw new IllegalArgumentException("auto_cleanup must be boolean");
  if(!(a.get("steps") instanceof List<?> list)||list.isEmpty()||list.size()>16||list.stream().anyMatch(x->!(x instanceof Map<?,?>)))throw new IllegalArgumentException("steps requires1..16 direct actions");
  var first=steps(a).get(0);
  var batch=new LinkedHashMap<String,Object>(Map.of("action","batch","snapshot_id","preflight","steps",a.get("steps"),"operation_timeout_s",DirectClientTiming.seconds(a)));
  if(driver.equals("testpilot")) {
   batch.put("driver",driver);
   for(String identity:List.of("expected_window","expected_form"))if(first.containsKey(identity))batch.put(identity,first.get(identity));
  } else batch.put("expected_window","");
  DirectTestClientService.validateAction(batch);
  if(driver.equals("testpilot")) {
   if(!TestPilotActionContract.hasAssertion(steps(a).get(steps(a).size()-1)))throw new IllegalArgumentException("Final explicit TestPilot assertion required");
   return JSON.fromJson(JSON.toJson(a),LinkedHashMap.class);
  }
  for(var step:steps(a))if(!step.containsKey("expect")&&!"wait".equals(step.get("action"))&&!"table_read".equals(step.get("action")))throw new IllegalArgumentException("Every mutating step needs an explicit expect");
  var last=steps(a).get(steps(a).size()-1);if(!last.containsKey("expect")&&!"wait".equals(last.get("action"))&&!last.containsKey("expect_count")&&!last.containsKey("expect_rows"))throw new IllegalArgumentException("Final explicit UI assertion required");
  return JSON.fromJson(JSON.toJson(a),LinkedHashMap.class);
 }

 private static Map<String,Object> validateWeb(Map<String,Object> request) {
  if (!Set.of("project","base_uuid","idempotency_key","steps","driver","application_id",
    "expected_binding","operation_timeout_s").containsAll(request.keySet())) {
   throw new IllegalArgumentException("Unsupported web UI run field");
  }
  required(request,"project");
  required(request,"idempotency_key");
  String uuid=required(request,"base_uuid");
  if (!UUID.fromString(uuid).toString().equals(uuid)) throw new IllegalArgumentException("Canonical base_uuid required");
  if (!required(request,"expected_binding").matches("[a-f0-9]{64}")) {
   throw new IllegalArgumentException("Expected publication binding from resolve_web_client_url is required");
  }
  if (request.containsKey("application_id")) required(request,"application_id");
  DirectClientTiming.seconds(request);
  if (!(request.get("steps") instanceof List<?> items) || items.isEmpty() || items.size()>16
    || items.stream().anyMatch(item -> !(item instanceof Map<?,?> step) || !(step.get("expect") instanceof Map<?,?> expected)
      || expected.isEmpty() || !Set.of("select_section","command","input","press","observe").contains(Objects.toString(step.get("action"),"")))) {
   throw new IllegalArgumentException("Web run requires 1..16 explicit semantic steps with postconditions");
  }
  if (JSON.toJson(request).getBytes(StandardCharsets.UTF_8).length>240*1024) {
   throw new IllegalArgumentException("Web request capacity exceeded");
  }
  for (Object item : items) {
   var step = obj(item);
   if (step.containsKey("highlight_elements")) {
    Object names = step.get("highlight_elements");
    if (!(names instanceof List<?> list) || list.isEmpty() || list.size() > 8
      || list.stream().anyMatch(name -> !(name instanceof String text) || text.isBlank() || text.length() > 128)
      || new HashSet<>(list).size() != list.size()) {
     throw new IllegalArgumentException("highlight_elements requires 1..8 unique exact element names");
    }
   }
  }
  return JSON.fromJson(JSON.toJson(request),LinkedHashMap.class);
 }
 public record RequestIdentity(String id,String sha256) { }

 /** Identify a validated request before attempting its durable reservation. */
 public static RequestIdentity requestIdentity(Map<String,Object> request) {
  return new RequestIdentity("ui-"+TaskSessionService.fingerprint(List.of(request.get("project"),request.get("idempotency_key"))),
   TaskSessionService.fingerprint(request));
 }

 public boolean hasReservation(RequestIdentity identity)throws Exception {
  synchronized(lock(identity.id())) {
   if(!Files.exists(file(identity.id()),LinkOption.NOFOLLOW_LINKS))return false;
   return identity.sha256().equals(read(identity.id()).get("request_sha256"));
  }
 }

 public Map<String,Object> start(Map<String,Object> input)throws Exception{
  var a=validate(input);var identity=requestIdentity(a);String id=identity.id();String digest=identity.sha256();
  synchronized(CLAIM){synchronized(lock(id)){
   if(Files.exists(file(id))){var d=read(id);if(!digest.equals(d.get("request_sha256")))throw new IllegalStateException("UI key arguments changed");return status(id);}
   try(var stream=Files.list(root)){var files=stream.filter(f->f.getFileName().toString().matches("ui-[a-f0-9]{64}[.]json")).limit(513).toList();if(files.size()>512)throw new IllegalStateException("Archive reviewed UI receipts first");for(Path f:files){var old=read(f.getFileName().toString().replace(".json",""));if(Objects.equals(old.get("project"),a.get("project"))&&(!Boolean.TRUE.equals(old.get("terminal"))||Boolean.TRUE.equals(old.get("outcome_unknown"))&&!Boolean.TRUE.equals(old.get("outcome_reviewed"))||!Boolean.TRUE.equals(old.get("cleanup_verified"))))throw new IllegalStateException("Inspect/cleanup original UI run: "+old.get("ui_run_id"));}}
   var d=new LinkedHashMap<String,Object>();d.put("ui_run_id",id);d.put("project",a.get("project"));d.put("base_uuid",a.get("base_uuid"));d.put("driver",a.getOrDefault("driver","direct"));d.put("request_sha256",digest);d.put("state","reserved");d.put("created_at_ms",System.currentTimeMillis());d.put("stage_at_ms",System.currentTimeMillis());d.put("phase_timings_ms",new LinkedHashMap<String,Object>());d.put("stage","queued");d.put("terminal",false);d.put("test_passed",false);d.put("cleanup_verified",false);d.put("total_steps",steps(a).size());
   if (isWeb(d)) d.put("web_cleanup_contract", 2);
   if (isWeb(d)) {
    d.put("timing_config",Map.of("operation_timeout_s",DirectClientTiming.seconds(a)));
    d.put("binding",a.get("expected_binding"));
   } else {
    d.put("timing_config",Map.of("operation_timeout_s",DirectClientTiming.seconds(a),"readiness_timeout_s",DirectClientStartup.timeout(a)));
    String prepKey="ui-run:"+id;d.put("preparation_id","prep-"+TaskSessionService.fingerprint(List.of(a.get("project"),prepKey)));
   }
   write(d);
   var gate=new CountDownLatch(1);var armed=new java.util.concurrent.atomic.AtomicBoolean();ACTIVE.add(key(id));var cancellation=new CancellationSource();CANCELLATIONS.put(key(id),cancellation);
   try{String job=BackgroundJobRegistry.getInstance().startJob("ui-run",progress->{gate.await();try{if(armed.get())execute(id,a,progress,cancellation);ACTIVE.remove(key(id));return JSON.toJson(status(id));}finally{ACTIVE.remove(key(id));CANCELLATIONS.remove(key(id),cancellation);}});d.put("job_id",job);write(d);armed.set(true);}finally{gate.countDown();if(!armed.get()){ACTIVE.remove(key(id));CANCELLATIONS.remove(key(id),cancellation);}}return brief(d);
  }}
 }
 private void stage(Map<String,Object>d,String stage,Consumer<Map<String,Object>> progress)throws Exception{long now=System.currentTimeMillis();var timings=new LinkedHashMap<>(obj(d.get("phase_timings_ms")));String previous=Objects.toString(d.get("stage"),"queued");long elapsed=Math.max(0,now-((Number)d.getOrDefault("stage_at_ms",now)).longValue());timings.put(previous,((Number)timings.getOrDefault(previous,0)).longValue()+elapsed);d.put("phase_timings_ms",timings);d.put("stage_at_ms",now);d.put("elapsed_ms",Math.max(0,now-((Number)d.getOrDefault("created_at_ms",now)).longValue()));d.put("stage",stage);write(d);progress.accept(Map.of("ui_run_id",d.get("ui_run_id"),"stage",stage));}
 private void execute(String id,Map<String,Object>a,Consumer<Map<String,Object>> progress,CancellationToken cancellation)throws Exception{
  if (isWeb(a)) {
   executeWeb(id,a,progress,cancellation);
   return;
  }
  var d=read(id);String client=null,session=null;boolean submitted=false,preparationAttempted=false;
  try{
   checkCancellation(cancellation);stage(d,"preparing",progress);preparationAttempted=true;var prep=backend.prepare(a,"ui-run:"+id,cancellation);checkCancellation(cancellation);if(!Objects.equals(prep.get("preparation_id"),d.get("preparation_id")))throw new IllegalStateException("Preparation identity changed");
   var c=backend.client((String)d.get("preparation_id"));d.put("startup",select(c,"pid","process_started_at","client_kind","startup_phase","protocol_connected","startup_diagnostics","startup_timeline","startup_error_type","startup_observation","test_user"));client=(String)c.get("client_id");if(client!=null)d.put("client_id",client);
   d.put("preparation_timeline",select(prep,"phase_timings_ms","elapsed_ms","slow_preparation","slowest_stage","slow_threshold_ms"));if(!Boolean.TRUE.equals(prep.get("ready"))){boolean unknown="outcome_unknown".equals(prep.get("state"));d.put("outcome_unknown",unknown);d.put("state",unknown?"outcome_unknown":"blocked");d.put("failed_stage",d.get("stage"));d.put("reason",prep.getOrDefault("reason",prep.get("state")));return;}
   if(!Objects.equals(TestPilotActionContract.driver(a),c.getOrDefault("driver","direct")))throw new IllegalStateException("Prepared UI driver differs from the assigned driver");
   if(!Objects.equals(a.get("test_user"),c.get("test_user")))throw new IllegalStateException("Prepared test user differs from the assigned user");
   client=(String)c.get("client_id");d.put("client_id",client);if(c.containsKey("launch_delivery"))d.put("launch_delivery",c.get("launch_delivery"));write(d);stage(d,"opening_session",progress);checkCancellation(cancellation);session="task-"+UUID.nameUUIDFromBytes((a.get("project")+"\0"+id).getBytes(StandardCharsets.UTF_8));d.put("session_id",session);write(d);if(!session.equals(backend.openSession((String)a.get("project"),client,id)))throw new IllegalStateException("Task session identity changed");
   var initial=backend.observe(session,client,a.containsKey("operation_timeout_s")?Map.of("operation_timeout_s",a.get("operation_timeout_s")):Map.of(),cancellation);checkCancellation(cancellation);if(!Boolean.TRUE.equals(initial.get("success")))throw new IllegalStateException("Initial UI observation failed");
   var first=steps(a).get(0);
   var window=obj(initial.get("window"));
   if(first.containsKey("expected_window")&&!Objects.equals(first.get("expected_window"),window.get("title"))
     ||first.containsKey("expected_form")&&!Objects.equals(first.get("expected_form"),window.get("form_name"))) {
    d.put("state","failed");d.put("failed_stage",d.get("stage"));d.put("reason","initial_window_mismatch_no_action_dispatched");return;
   }
   var action=new LinkedHashMap<String,Object>(Map.of("action","batch","snapshot_id",initial.get("snapshot_id"),"idempotency_key","ui-run:"+id,"steps",steps(a),"response_mode","full"));
   for(String identity:List.of("expected_window","expected_form"))if(first.containsKey(identity))action.put(identity,first.get(identity));
   if(a.containsKey("driver"))action.put("driver",a.get("driver"));
   if(a.containsKey("operation_timeout_s"))action.put("operation_timeout_s",a.get("operation_timeout_s"));
   checkCancellation(cancellation);stage(d,"dispatching",progress);checkCancellation(cancellation);submitted=true;d.put("execution_state","dispatch_claimed");write(d);var receipt=backend.submit(session,client,action);d.put("action_receipt",receipt);write(d);stage(d,"waiting_for_result",progress);
   var full=backend.collect(session,client,receipt,cancellation);d.put("details",full);if(full.get("artifacts") instanceof List<?>)d.put("artifacts",full.get("artifacts"));checkCancellation(cancellation);var summary=DirectTestClientService.present(full,Map.of("action","batch","response_mode","summary","steps",steps(a)),Objects.toString(receipt.get("operation_id"),"unavailable"));summary.put("details_tool","edt_ui_run");summary.put("details_action","details");summary.put("ui_run_id",id);if(full.containsKey("task_collection_verified"))summary.put("task_collection_verified",full.get("task_collection_verified"));if(full.containsKey("task_collection_error_type"))summary.put("task_collection_error_type",full.get("task_collection_error_type"));d.put("summary",summary);
   boolean unknown=Boolean.TRUE.equals(full.get("outcome_unknown"));d.put("outcome_unknown",unknown);boolean pass=!unknown&&!Boolean.FALSE.equals(full.get("task_collection_verified"))&&Boolean.TRUE.equals(full.get("success"))&&Boolean.TRUE.equals(full.get("postcondition_verified"))&&((Number)summary.get("verified_steps")).intValue()==steps(a).size();d.put("test_passed",pass);d.put("execution_state",unknown?"outcome_unknown":"observed");d.put("state",unknown?"outcome_unknown":pass?"completed":"failed");if(!pass)d.put("failed_stage",d.get("stage"));if(Boolean.FALSE.equals(full.get("task_collection_verified")))d.put("reason","task_collection_failed_inspect_saved_execution_result");write(d);
  }catch(CancellationException cancelled){d.put("failed_stage",d.get("stage"));d.put("state","cancelled");d.put("cancellation_requested",true);d.put("test_passed",false);d.put("outcome_unknown",submitted);d.put("reason",submitted?"cancelled_after_dispatch_inspect_business_result":"cancelled_before_ui_dispatch");}
  catch(Exception e){
   d.put("failed_stage",d.get("stage"));
   boolean cancelled=cancellation.isCancelled();
   boolean unknown=submitted||!cancelled&&preparationAttempted;
   d.put("state",cancelled?"cancelled":unknown?"outcome_unknown":"failed");
   d.put("outcome_unknown",unknown);
   d.put("error_type",e.getClass().getSimpleName());
   d.put("reason",cancelled?"cancelled_inspect_owned_cleanup_and_business_result":"inspect_original_stage_and_receipts_no_replay");
  }
  finally{
   try{if(!d.containsKey("startup")){var c=backend.client((String)d.get("preparation_id"));d.put("startup",select(c,"pid","process_started_at","client_kind","startup_phase","startup_diagnostics","startup_timeline","startup_error_type","startup_observation"));}}catch(Exception unavailable){d.put("startup_observation_available",false);}
   String capture=Objects.toString(a.getOrDefault("capture","on_failure"));boolean pass=Boolean.TRUE.equals(d.get("test_passed"));if(!cancellation.isCancelled()&&client!=null&&!capture.equals("none")&&(capture.equals("final_and_failure")||pass&&capture.equals("final")||!pass&&capture.equals("on_failure")))try{stage(d,"capturing",progress);var artifacts=new ArrayList<Object>();if(d.get("artifacts") instanceof List<?> original)artifacts.addAll(original);artifacts.addAll(backend.capture(client));d.put("artifacts",artifacts);}catch(Exception unavailable){d.put("capture_error_type",unavailable.getClass().getSimpleName());}
   write(d);if(!preparationAttempted)d.put("cleanup_verified",true);else if(cancellation.isCancelled()||!Boolean.FALSE.equals(a.getOrDefault("auto_cleanup",true))){stage(d,"cleanup",progress);cleanupOwn(d,client,session,null);}
   stage(d,"finished",progress);d.put("terminal",true);write(d);
  }
 }

 private static boolean isWeb(Map<String,Object> receipt) {
  return "web".equals(receipt.get("driver"));
 }

 private void executeWeb(String id, Map<String,Object> request, Consumer<Map<String,Object>> progress,
   CancellationToken cancellation)throws Exception {
  var receipt=read(id);
  try {
   checkCancellation(cancellation);
   stage(receipt,"web_preflight",progress);
   var result=backend.runWeb(root,request,(phase,evidence)->{
    switch (phase) {
     case "web_bound" -> receipt.put("application_id",evidence.get("application_id"));
     case "web_storage" -> receipt.put("web_runner_directory", evidence.get("directory"));
     case "web_process", "web_contained" -> receipt.put("web_process",new LinkedHashMap<>(evidence));
     case "web_dispatch" -> {
      receipt.put("execution_state", "dispatch_claimed");
      receipt.put("web_dispatched", true);
     }
     case "web_cleanup" -> {
      receipt.put("cleanup_verified", Boolean.TRUE.equals(evidence.get("cleaned")));
      if (evidence.containsKey("descendants")) {
       var proof = new LinkedHashMap<>(obj(receipt.get("web_process")));
       proof.put("descendants", evidence.get("descendants"));
       receipt.put("web_process", proof);
      }
     }
     default -> throw new IllegalArgumentException("Unknown web stage");
    }
    stage(receipt,phase,progress);
   },cancellation);
   checkCancellation(cancellation);
   receipt.put("details",result);
   if (result.get("artifacts") instanceof List<?> artifacts && !artifacts.isEmpty()) receipt.put("artifacts", artifacts);
   int verified=((Number)result.getOrDefault("verified_steps",0)).intValue();
   boolean cleaned=Boolean.TRUE.equals(receipt.get("cleanup_verified")) && Boolean.TRUE.equals(result.get("children_stopped"));
   boolean pass=cleaned && Boolean.TRUE.equals(result.get("browser_closed"))
     && Boolean.TRUE.equals(result.get("success")) && verified==steps(request).size();
   boolean actionUnproven=result.get("steps") instanceof List<?> items
     && items.stream().anyMatch(item -> obj(item).containsKey("action_error_type"));
   boolean unproven=actionUnproven || Set.of("web_steps","web_result").contains(Objects.toString(result.get("stage"),""));
   receipt.put("cleanup_verified",cleaned);
   receipt.put("test_passed",pass);
   receipt.put("outcome_unknown",unproven);
   receipt.put("state",unproven?"outcome_unknown":pass?"completed":"failed");
   receipt.put("execution_state",unproven?"outcome_unknown":"observed");
   receipt.put("summary",Map.of("verified_steps",verified,"total_steps",steps(request).size(),
     "stage",Objects.toString(result.get("stage"),"unknown")));
   if (!pass) receipt.put("reason",Objects.toString(result.get("stage"),"web_result_unavailable"));
  } catch(Exception failure) {
   boolean cancelled=cancellation.isCancelled() || failure instanceof CancellationException;
   boolean dispatched="dispatch_claimed".equals(receipt.get("execution_state"));
   receipt.put("state",cancelled?"cancelled":dispatched?"outcome_unknown":"failed");
   receipt.put("outcome_unknown",dispatched);
   receipt.put("test_passed",false);
   receipt.put("failed_stage",receipt.get("stage"));
   receipt.put("error_type",failure.getClass().getSimpleName());
   receipt.put("reason",cancelled?"web_cancelled":"web_runner_failed_inspect_original_receipt");
  } finally {
   if (!receipt.containsKey("web_runner_directory") && !receipt.containsKey("web_process")) {
    receipt.put("cleanup_verified", true);
   }
   receipt.put("terminal",true);
   stage(receipt,"finished",progress);
  }
 }
 private static Map<String,Object> select(Map<String,Object> m,String...keys){var out=new LinkedHashMap<String,Object>();for(String k:keys)if(m.containsKey(k))out.put(k,m.get(k));return out;}
 private static void checkCancellation(CancellationToken token) {
  if(token.isCancelled())throw new CancellationException("UI run cancellation requested");
 }

 /** Requests cancellation of this run. Its owner retains the reservation until cleanup finishes. */
 public Map<String,Object> cancel(String id)throws Exception {
  synchronized(lock(id)) {
   var receipt=read(id);
   if(!ACTIVE.contains(key(id)))return status(id);
   var cancellation=CANCELLATIONS.get(key(id));
   if(cancellation==null)throw new IllegalStateException("Active UI cancellation owner unavailable");
   cancellation.cancel();
   receipt.put("cancellation_requested",true);
   write(receipt);
   return status(id);
  }
 }

 /** An architect reviews the saved business outcome after owned processes have stopped. */
 public Map<String,Object> reviewPreview(String id)throws Exception {
  synchronized(lock(id)) {
   var receipt=read(id);
   if(ACTIVE.contains(key(id))||!Boolean.TRUE.equals(receipt.get("terminal"))
     ||!Boolean.TRUE.equals(receipt.get("cleanup_verified"))) {
    throw new IllegalStateException("UI outcome review requires settled work and verified cleanup");
   }
   if(!Boolean.TRUE.equals(receipt.get("outcome_unknown")))throw new IllegalStateException("UI outcome is already known");
   var preview=brief(receipt);
   preview.put("receipt_sha256",TaskSessionService.fingerprint(receipt));
   return preview;
  }
 }

 public Map<String,Object> review(String id,String expectedReceipt,String verifiedOutcome)throws Exception {
  synchronized(lock(id)) {
   var preview=reviewPreview(id);
   if(!Objects.equals(expectedReceipt,preview.get("receipt_sha256")))throw new IllegalStateException("STALE_UI_REVIEW");
   if(verifiedOutcome==null||verifiedOutcome.isBlank()||verifiedOutcome.length()>4096)throw new IllegalArgumentException("Verified business outcome required (max4096)");
   var receipt=read(id);
   if(Boolean.FALSE.equals(receipt.get("session_closed"))){
    var submitted=obj(receipt.get("action_receipt"));var observed=obj(receipt.get("details"));
    Map<String,Object> settledAction=Map.of();
    if(Boolean.TRUE.equals(observed.get("task_collection_verified"))
      &&submitted.get("job_id") instanceof String job
      &&submitted.get("operation_id") instanceof String operation&&operation.equals(observed.get("operation_id"))
      &&submitted.get("client_id") instanceof String owner&&owner.equals(receipt.get("client_id"))){
     settledAction=Map.of("job_id",job,"operation_id",operation,"client_id",owner);
    }
    boolean closed=backend.closeReviewedSession((String)receipt.get("session_id"),(String)receipt.get("client_id"),id,
      expectedReceipt,verifiedOutcome,settledAction);
    if(!closed)throw new IllegalStateException("Reviewed task session closure is unconfirmed");
    receipt.put("session_closed",true);
   }
   receipt.put("outcome_reviewed",true);
   receipt.put("review",Map.of("verified_outcome",verifiedOutcome,"receipt_sha256",expectedReceipt,"reviewed_at_ms",System.currentTimeMillis()));
   write(receipt);
   return status(id);
  }
 }
 private Map<String,Object> brief(Map<String,Object>d){var out=select(d,"ui_run_id","project","base_uuid","driver","application_id","binding","launch_delivery","web_process","preparation_id","client_id","session_id","job_id","state","stage","terminal","test_passed","outcome_unknown","outcome_reviewed","review","cancellation_requested","execution_state","failed_stage","reason","error_type","total_steps","timing_config","startup","preparation_timeline","summary","artifacts","capture_error_type","cleanup_verified","cleanup","cleanup_error_type","session_closed","phase_timings_ms","elapsed_ms");if(!Boolean.TRUE.equals(d.get("terminal"))&&d.get("created_at_ms") instanceof Number began)out.put("elapsed_ms",Math.max(0,System.currentTimeMillis()-began.longValue()));out.put("historical_result",true);out.put("automatic_replay",false);return out;}
 public Map<String,Object> status(String id)throws Exception{synchronized(lock(id)){var d=read(id);var out=brief(d);if(ACTIVE.contains(key(id)))out.put("terminal",false);if(ACTIVE.contains(key(id))&&"preparing".equals(d.get("stage")))try{out.put("preparation_progress",backend.preparationProgress((String)d.get("preparation_id")));var c=backend.client((String)d.get("preparation_id"));if(!c.isEmpty())out.put("startup",select(c,"pid","process_started_at","startup_phase","startup_timeline","startup_diagnostics","startup_error_type"));}catch(Exception unavailable){out.put("live_progress_available",false);}if(!ACTIVE.contains(key(id))&&!Boolean.TRUE.equals(d.get("terminal")))markInterrupted(out);return out;}}
 public Map<String,Object> details(String id)throws Exception{synchronized(lock(id)){return read(id);}}
 private static void markInterrupted(Map<String,Object> receipt) {
  receipt.put("state","outcome_unknown");
  receipt.put("outcome_unknown",true);
  receipt.put("terminal",true);
  receipt.put("test_passed",false);
  receipt.put("reason","interrupted_or_unclaimed_no_replay");
 }
 private void cleanupOwn(Map<String,Object>d,String client,String session,Map<String,Object> expectedPlan)throws Exception{
  try{var plan=expectedPlan==null?backend.cleanupPlan((String)d.get("preparation_id")):expectedPlan;var cleanup=backend.cleanup((String)d.get("preparation_id"),(String)plan.get("plan_sha256"));d.put("cleanup",cleanup);d.put("cleanup_verified",Boolean.TRUE.equals(cleanup.get("cleaned")));}catch(Exception preserved){d.put("cleanup_verified",false);d.put("cleanup_error_type",preserved.getClass().getSimpleName());}
  if(session!=null&&client!=null)try{d.put("session_closed",backend.closeSession(session,client));}catch(Exception preserved){d.put("session_closed",false);}
   String id=(String)d.get("ui_run_id");
   if(!ACTIVE.contains(key(id))&&!Boolean.TRUE.equals(d.get("terminal"))&&Boolean.TRUE.equals(d.get("cleanup_verified"))) {
    markInterrupted(d);
   }
   write(d);
 }
 public Map<String, Object> cleanupPreview(String id) throws Exception {
  synchronized (lock(id)) {
   if (ACTIVE.contains(key(id))) throw new IllegalStateException("UI run still active");
   var receipt = read(id);
   var preview = select(receipt, "ui_run_id", "preparation_id", "client_id", "session_id",
     "terminal", "state", "cleanup_verified");
   preview.put("preparation_plan", isWeb(receipt)
     ? WebUiExecution.cleanupPlan(root, (String) receipt.get("web_runner_directory"), obj(receipt.get("web_process")))
     : backend.cleanupPlan((String) receipt.get("preparation_id")));
   preview.put("plan_sha256", TaskSessionService.fingerprint(preview));
   return preview;
  }
 }

 public Map<String, Object> cleanup(String id, String expected) throws Exception {
  synchronized (lock(id)) {
   var preview = cleanupPreview(id);
   if (!Objects.equals(preview.get("plan_sha256"), expected)) {
    throw new IllegalStateException("STALE_CLEANUP_PREVIEW");
   }
   var receipt = read(id);
   if (isWeb(receipt)) {
    if (!Boolean.TRUE.equals(receipt.get("cleanup_verified"))) cleanupWeb(receipt);
   } else {
    cleanupOwn(receipt, (String) receipt.get("client_id"), (String) receipt.get("session_id"),
      obj(preview.get("preparation_plan")));
   }
   return status(id);
  }
 }

 private void cleanupWeb(Map<String, Object> receipt) throws Exception {
  var proof = WebUiExecution.captureCleanupProof(obj(receipt.get("web_process")));
  receipt.put("web_process", proof);
  write(receipt);
  String directory = (String) receipt.get("web_runner_directory");
  boolean noResourcesCreated = directory == null
    && receipt.get("web_cleanup_contract") instanceof Number contract && contract.intValue() == 2
    && !proof.containsKey("pid");
  boolean cleaned = noResourcesCreated || WebUiExecution.cleanupInterrupted(root, directory, proof,
    Boolean.TRUE.equals(receipt.get("web_dispatched")));
  receipt.put("cleanup_verified", cleaned);
  if (cleaned && !Boolean.TRUE.equals(receipt.get("terminal"))) markInterrupted(receipt);
  write(receipt);
 }
}

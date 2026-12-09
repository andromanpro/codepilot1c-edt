// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.edt.development;

import java.io.*;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import com.google.gson.*;
import org.eclipse.core.resources.ResourcesPlugin;
import com.codepilot1c.core.edt.infobase.InfobasePaths;
import com.codepilot1c.core.edt.infobase.InfobaseWorkflow;
import com.codepilot1c.core.edt.runtime.EdtRuntimeService;
import com._1c.g5.v8.dt.platform.services.core.runtimes.execution.impl.RuntimeExecutionCommandBuilder;
import com._1c.g5.v8.dt.platform.services.core.runtimes.execution.impl.RuntimeExecutionCommandBuilder.ThickClientMode;
import com.codepilot1c.core.tools.workspace.BackgroundJobRegistry;
import com.codepilot1c.runtime.agent.CancellationToken;

/** Stage1 owns its local client and private pipe. Never attaches to an arbitrary listening port. */
public final class DirectTestClientService {
    private static final Gson JSON=new GsonBuilder().serializeNulls().setObjectToNumberStrategy(ToNumberPolicy.BIG_DECIMAL).create();
    private static final Map<String,Pipe> PIPES=new ConcurrentHashMap<>();
    private static final Map<String,DirectClientJournal> JOURNALS=new ConcurrentHashMap<>();
    private static final Map<String,Object> LOCKS=new ConcurrentHashMap<>();
    private static final List<String> RESOURCES=List.of("worker.py","tables.py","client_binding.py","vendor/tc1c.py","vendor/_collection.py","vendor/guids.py","vendor/LICENSE","vendor/SOURCE.json");
    private static final Object START_LOCK=new Object();
    private final Path root;
    private final EdtRuntimeService runtime=new EdtRuntimeService();
    public DirectTestClientService()throws Exception{
        this(ResourcesPlugin.getWorkspace().getRoot().getLocation().toFile().toPath()
                .resolve(".metadata/.plugins/com.codepilot1c.core/direct-test-client"));
    }
    DirectTestClientService(Path root) throws Exception {
        this.root = root;
        Files.createDirectories(root);
    }
    private Path dir(String id){if(id==null||!id.matches("[a-f0-9]{32}"))throw new IllegalArgumentException("Invalid client_id");return root.resolve(id);}
    private Object lock(String id){return LOCKS.computeIfAbsent(id,k->new Object());}
    private Map<String,Object> load(String id)throws Exception {return loadState(dir(id));}
    TestClientDelivery launchDelivery(String id)throws Exception {
        return TestClientDelivery.read(load(id));
    }
    @SuppressWarnings("unchecked") private static Map<String,Object> loadState(Path folder)throws Exception {
        Path file=folder.resolve("client.json");if(Files.isSymbolicLink(file)||Files.isSymbolicLink(folder)||Files.size(file)>32768)throw new IllegalStateException("Client storage changed");return JSON.fromJson(Files.readString(file,StandardCharsets.UTF_8),LinkedHashMap.class);
    }
    static String reserveDirectory(Path root)throws Exception {
        // Tools instantiate services per request; the reservation lock must span instances.
        synchronized(START_LOCK){
            try(var files=Files.list(root)){long count=0;for(Path path:files.filter(Files::isDirectory).toList()){try{if(!Boolean.TRUE.equals(loadState(path).get("cleaned")))count++;}catch(Exception unavailable){count++;}}if(count>=4)throw new IllegalStateException("Clean up existing direct clients before starting another");}
            String id=UUID.randomUUID().toString().replace("-","");Files.createDirectory(root.resolve(id));return id;
        }
    }
    private void save(String id,Map<String,Object> state)throws Exception{
        Path file=dir(id).resolve("client.json"),tmp=dir(id).resolve("client.tmp");if(Files.isSymbolicLink(file)||Files.isSymbolicLink(tmp))throw new IllegalStateException("Client storage changed");Files.writeString(tmp,JSON.toJson(state),StandardCharsets.UTF_8);Files.move(tmp,file,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
    }
    private static String required(Map<String,Object> a,String key){return RuntimeExecutionPlan.required(a,key);}
    private static String baseHash(String connection){return ClientBindingVerifier.targetHash(connection);}
    private static List<String> resources(String driver)throws Exception {
        if(driver.equals("direct"))return RESOURCES;
        var names=new ArrayList<String>(List.of("testpilot_worker.py","client_binding.py","testpilot/SOURCE.json"));
        try(var input=DirectTestClientService.class.getResourceAsStream("/resources/test-client/testpilot/SOURCE.json")) {
            if(input==null)throw new IllegalStateException("Packaged TestPilot source manifest missing");
            var manifest=JsonParser.parseString(new String(input.readAllBytes(),StandardCharsets.UTF_8)).getAsJsonObject();
            var files=manifest.getAsJsonObject("files");
            if(files==null||files.size()>100)throw new IllegalStateException("Invalid TestPilot source manifest");
            for(String name:files.keySet()) {
                if(!name.matches("[A-Za-z_][A-Za-z0-9_]*[.]py|LICENSE"))throw new IllegalStateException("Invalid packaged TestPilot resource");
                names.add("testpilot/"+name);
            }
        }
        return names;
    }
    private DirectClientJournal journal(String id)throws Exception{
        DirectClientJournal existing=JOURNALS.get(id);if(existing!=null)return existing;
        synchronized(lock(id)){existing=JOURNALS.get(id);if(existing==null){existing=new DirectClientJournal(dir(id).resolve("operations"));JOURNALS.put(id,existing);}return existing;}
    }
    private void verifyTarget(Map<String,Object> state)throws Exception{
        String project=String.valueOf(state.get("project"));var base=runtime.resolveDefaultInfobase(project);
        if(base==null||!base.getUuid().toString().equals(state.get("base_uuid"))||!baseHash(base.getConnectionString().asConnectionString()).equals(state.get("base_identity_sha256")))throw new IllegalStateException("Project binding changed; no TestClient action dispatched");
        var delivery=TestClientDelivery.read(state);
        if(delivery!=null&&!delivery.synchronizedTarget(runtime,project,base))
            throw new IllegalStateException("Extension is no longer native EQUAL; no TestClient action dispatched");
        verifyProcess(state);
    }
    private static ProcessHandle verifyProcess(Map<String,Object> state)throws Exception{
        long pid=((Number)state.get("pid")).longValue();var process=ProcessHandle.of(pid).orElseThrow(()->new IllegalStateException("Owned TestClient exited"));
        if(!process.isAlive()||!process.info().startInstant().map(Instant::toString).orElse("").equals(state.get("process_started_at")))throw new IllegalStateException("Owned process identity changed");
        var info=process.info();String executable=info.command().orElseThrow();
        if(!Set.of("1cv8.exe","1cv8c.exe").contains(Path.of(executable).getFileName().toString().toLowerCase(Locale.ROOT)))throw new IllegalStateException("Unsupported owned client executable");
        // One correlated process snapshot supplies both target and port. On Windows the
        // existing WMI helper also checks executable/start time before returning arguments.
        var arguments=info.arguments().map(List::of).orElseGet(()->{try{return ClientBindingVerifier.windowsArguments(pid,executable,info.startInstant().orElseThrow());}catch(Exception e){throw new IllegalStateException("Process arguments unavailable");}});
        if(!ClientBindingVerifier.processTarget(arguments).equals(state.get("base_identity_sha256")))throw new IllegalStateException("Live TestClient targets another base");
        if(!process.isAlive()||!process.info().startInstant().map(Instant::toString).orElse("").equals(state.get("process_started_at")))throw new IllegalStateException("Owned process changed during verification");
        String port=state.get("port").toString();boolean matched=false;
        for(int i=0;i+1<arguments.size();i++)if(arguments.get(i).equalsIgnoreCase("-TPort")&&arguments.get(i+1).equals(port))matched=true;
        if(!matched)throw new IllegalStateException("Owned TestClient port changed");return process;
    }
    public Map<String,Object> start(Map<String,Object> args)throws Exception {return start(args,id->{});}
    public Map<String,Object> start(Map<String,Object> args,java.util.function.Consumer<String> reserved)throws Exception {
        return start(args,reserved,CancellationToken.none());
    }
    public Map<String,Object> start(Map<String,Object> args,java.util.function.Consumer<String> reserved,CancellationToken cancellation)throws Exception {
        checkCancellation(cancellation);
        if(!System.getProperty("os.name","").toLowerCase(Locale.ROOT).contains("windows"))throw new IllegalStateException("Direct TestClient stage1 supports Windows only");
        String driver=TestPilotActionContract.driver(args);
        var timeline=new StartupTimeline();int readinessSeconds=DirectClientStartup.timeout(args);String clientKind=DirectClientStartup.kind(args);
        String project=required(args,"project");var base=runtime.resolveDefaultInfobase(project);if(base==null)throw new IllegalStateException("Bind a permitted test base first");
        String testUser=TestClientAccess.requestedUser(args);
        var testAccess=TestClientAccess.configured(testUser,base.getUuid().toString(),System.getenv());
        var delivery=TestClientDelivery.read(args);
        if(args.containsKey("base_uuid")&&!base.getUuid().toString().equals(required(args,"base_uuid")))
            throw new IllegalStateException("TestClient base_uuid differs from the current application");
        try (var baseLease = InfobaseWorkflow.useInfobase(project, base)) {
        Map<String,Object> delivered=null;
        if(delivery==null){
            if(!Boolean.TRUE.equals(runtime.synchronizationState(project,base).get("configuration_synchronized")))throw new IllegalStateException("Project/base must be native EQUAL; this command never updates the base");
        }else{
            if(!delivery.synchronizedTarget(runtime,project,base))throw new IllegalStateException("Extension/base must be native EQUAL; deliver the extension before starting TestClient");
            timeline.next("checking_extension_delivery");
            delivered=delivery.verify(project,cancellation);
        }
        timeline.next("selecting_python");try(var selection=PythonEnvironmentService.workspace().select(args)){
        Path python=selection.python();
        String id=reserveDirectory(root);
        var state=new LinkedHashMap<String,Object>();state.put("client_id",id);state.put("project",project);state.put("base_uuid",base.getUuid().toString());state.put("base_identity_sha256",baseHash(base.getConnectionString().asConnectionString()));state.put("state","starting");state.put("driver",driver);state.put("client_kind",clientKind);state.put("startup_phase","preparing_worker");state.put("protocol_connected",false);if(selection.environmentId()!=null)state.put("environment_id",selection.environmentId());
        if(delivered!=null){TestClientDelivery.copyFields(args,state);state.put("launch_delivery",delivered);}
        if(testUser!=null)state.put("test_user",testUser);
        timeline.next("preparing_worker");state.put("startup_timeline",timeline.snapshot());save(id,state);reserved.accept(id);
        try(var cancellationRegistration=cancellation.onCancel(()->abortProtocol(id))){
            checkCancellation(cancellation);
            Path worker=dir(id).resolve("worker");Files.createDirectory(worker);
            var ownedFiles=new LinkedHashMap<String,String>();state.put("worker_files_sha256",ownedFiles);save(id,state);
            for(String name:resources(driver)){Path file=worker.resolve(name);Files.createDirectories(file.getParent());try(var input=DirectTestClientService.class.getResourceAsStream("/resources/test-client/"+name)){if(input==null)throw new IllegalStateException("Packaged TestClient worker missing");Files.copy(input,file);}ownedFiles.put(name,HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file))));save(id,state);}
            if(driver.equals("testpilot")) {
                var manifest=JsonParser.parseString(Files.readString(worker.resolve("testpilot/SOURCE.json"))).getAsJsonObject();
                for(var entry:manifest.getAsJsonObject("files").entrySet())
                    if(!Objects.equals(ownedFiles.get("testpilot/"+entry.getKey()),entry.getValue().getAsString()))
                        throw new IllegalStateException("TestPilot source differs from its pinned manifest");
            }
            Path artifacts=null;
            if(driver.equals("testpilot")) {
                artifacts=root.resolveSibling("testpilot-artifacts").resolve(id);
                Files.createDirectories(artifacts.getParent());
                Files.createDirectory(artifacts);
                if(!artifacts.toRealPath().equals(artifacts))throw new IllegalStateException("TestPilot evidence storage moved");
                state.put("api_journal",artifacts.toString());save(id,state);
            }
            Pipe pipe=new Pipe(python,worker.resolve(driver.equals("testpilot")?"testpilot_worker.py":"worker.py"),dir(id),selection.environmentId()==null?null:python.getParent().getParent().getParent().resolve("temp"));PIPES.put(id,pipe);state.put("worker_pid",pipe.process.pid());state.put("worker_started_at",pipe.process.info().startInstant().orElseThrow().toString());save(id,state);
            checkCancellation(cancellation);var probe=pipe.call(Map.of("action","probe"));if(!Boolean.TRUE.equals(probe.get("success")))throw new IllegalStateException("Python runtime requires pywin32 and cryptography; prepare the explicit isolated runtime first");
            int port;try(var reservation=new ServerSocket(0,1,java.net.InetAddress.getByName("127.0.0.1"))){port=reservation.getLocalPort();}
            var info=runtime.resolveThickClientInfo(base);var access=testAccess==null?runtime.resolveAccessSettings(base):testAccess;
            Path executable=clientKind.equals("thick")?info.component().getFile().toPath():info.component().getFile().toPath().resolveSibling("1cv8c.exe");if(!Files.isRegularFile(executable))throw new IllegalStateException("Selected platform client executable unavailable");
            var version=com.sun.jna.platform.win32.VersionUtil.getFileVersionInfo(executable.toString());int ms=version.dwFileVersionMS.intValue(),ls=version.dwFileVersionLS.intValue();String platform=(ms>>>16)+"."+(ms&65535)+"."+(ls>>>16)+"."+(ls&65535);
            var builder=new RuntimeExecutionCommandBuilder(executable.toFile(),ThickClientMode.ENTERPRISE);builder.forInfobase(base.getConnectionString(),false);builder.clientType(clientKind.equals("thick")?com._1c.g5.v8.dt.platform.services.model.ClientType.THICK_CLIENT:com._1c.g5.v8.dt.platform.services.model.ClientType.THIN_CLIENT);
            if(access.isInfobaseAuthentication()){if(access.getUserName()!=null)builder.userName(access.getUserName());if(access.getPassword()!=null)builder.userPassword(access.getPassword());}else builder.osAuthentication(true);
            builder.disableStartupDialogs().disableStartupMessages().logTo(dir(id).resolve("client.log").toFile(),true);
            timeline.next("launching_process");state.put("startup_timeline",timeline.snapshot());save(id,state);var command=builder.toProcessBuilder();command.command().addAll(List.of("/TESTCLIENT","-TPort",Integer.toString(port)));if((ms>>>16)==8&&(ms&65535)>=5)command.command().add("/i85");command.directory(dir(id).toFile());command.environment().clear();command.environment().putAll(RunnerEnvironment.isolated(System.getenv()));command.redirectErrorStream(true);command.redirectOutput(dir(id).resolve("process.log").toFile());checkCancellation(cancellation);Process child=command.start();
            timeline.next("connecting_protocol");state.put("startup_timeline",timeline.snapshot());state.put("startup_phase","connecting_protocol");state.put("pid",child.pid());state.put("process_started_at",child.info().startInstant().orElseThrow().toString());state.put("port",Integer.toString(port));save(id,state);
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(35);Map<String,Object> connected=null;
            var connection=new LinkedHashMap<String,Object>(Map.of("action","connect","port",port,"pid",child.pid(),"platform_version",platform));
            if(artifacts!=null){connection.put("artifacts_dir",artifacts.toString());connection.put("process_started_at",state.get("process_started_at"));}
            while(System.nanoTime()<deadline){checkCancellation(cancellation);verifyProcess(state);connected=pipe.call(connection);if(Boolean.TRUE.equals(connected.get("success")))break;if(!"rejected".equals(connected.get("state")))throw new IllegalStateException("TestClient handshake failed; inspect original startup");Thread.sleep(250);}
            if(connected==null||!Boolean.TRUE.equals(connected.get("success")))throw new IllegalStateException("Owned TestClient protocol did not become ready");
            timeline.next("waiting_for_ui");state.put("startup_timeline",timeline.snapshot());state.put("protocol_connected",true);state.put("startup_phase","waiting_for_ui");save(id,state);
            var ready=DirectClientStartup.await(msLeft->pipe.call(Map.of("operation","ready","startup_timeout_ms",msLeft)),()->{checkCancellation(cancellation);verifyTarget(state);},readinessSeconds,System::nanoTime);
            checkCancellation(cancellation);state.put("startup_diagnostics",ready);save(id,state);if(!Boolean.TRUE.equals(ready.get("ready")))throw new IllegalStateException("Owned TestClient UI readiness failed: "+ready.get("state")+"; no UI mutation was dispatched; inspect edt_test_client status using this client_id");
            timeline.finish("ready");state.put("startup_timeline",timeline.snapshot());state.put("startup_observation",startupObservation(state));state.put("ui_ready",true);state.put("startup_phase","ready");verifyTarget(state);state.put("state","running");state.put("platform_version",platform);save(id,state);return status(id);
        }catch(Exception error){timeline.finish("failed");state.put("startup_timeline",timeline.snapshot());state.put("startup_error_type",error.getClass().getSimpleName());state.put("startup_observation",startupObservation(state));state.put("state","start_failed");save(id,state);try{stop(id);}catch(Exception preserved){error.addSuppressed(preserved);}throw new IllegalStateException("client_id="+id+" start failed: "+error.getMessage(),error);}
        }
        }
    }
    public Map<String,Object> status(String id)throws Exception {
        var state=load(id);var out=new LinkedHashMap<String,Object>();for(String key:List.of("client_id","project","base_uuid","base_identity_sha256","state","platform_version","pid","process_started_at","cleaned","operations_retained","environment_id","ui_ready","client_kind","driver","api_journal","startup_phase","protocol_connected","startup_diagnostics","startup_timeline","startup_error_type","startup_observation","launch_delivery","test_user"))if(state.containsKey(key))out.put(key,state.get(key));out.put("transport","testclient");
        if(state.get("startup_timeline") instanceof Map<?,?>)out.put("startup_timeline",StartupTimeline.live(TaskSessionService.object(state.get("startup_timeline")),System.currentTimeMillis()));boolean verified=false;if(PIPES.containsKey(id))try{verifyTarget(state);verified=true;}catch(Exception unavailable){}out.put("live_client_binding_verified",verified);Pipe current=PIPES.get(id);out.put("connected",verified&&current!=null&&current.available()&&"running".equals(state.get("state")));return out;
    }
    private Map<String,Object> startupObservation(Map<String,Object> state){
        var out=new LinkedHashMap<String,Object>();out.put("observed_before_owned_process_stop",true);
        try{var process=verifyProcess(state);out.put("process_alive",process.isAlive());var listed=ProcessWindowCapture.execute("list",process.pid(),null,null);var rows=(List<?>)listed.get("processes");var row=TaskSessionService.object(rows.get(0));var windows=(List<?>)row.get("windows");out.put("window_count",windows.size());out.put("visible_window_count",windows.stream().map(TaskSessionService::object).filter(w->Boolean.TRUE.equals(w.get("visible"))).count());out.put("observation_available",true);}
        catch(Exception unavailable){out.put("observation_available",false);out.put("observation_error_type",unavailable.getClass().getSimpleName());}
        return out;
    }
    public Map<String,Object> observe(Map<String,Object> args)throws Exception {
        String id=required(args,"client_id");var state=load(id);if(!"running".equals(state.get("state")))throw new IllegalStateException("Direct client is not running");verifyTarget(state);
        if ("tooltip".equals(args.get("view"))) {
            if (!"testpilot".equals(state.get("driver"))) {
                throw new IllegalArgumentException("Tooltip observation requires an owned TestPilot client");
            }
            if (!Set.of("transport", "client_id", "view", "snapshot_id", "element", "operation_timeout_s")
                    .containsAll(args.keySet())) {
                throw new IllegalArgumentException("Tooltip observation accepts an exact element and snapshot_id");
            }
            var payload = new LinkedHashMap<String,Object>();
            payload.put("operation", "tooltip");
            payload.put("element", required(args, "element"));
            payload.put("snapshot_id", required(args, "snapshot_id"));
            if (args.containsKey("operation_timeout_s")) payload.put("operation_timeout_s", args.get("operation_timeout_s"));
            DirectClientTiming.validate(payload);
            var result = pipe(id).call(payload);
            result.put("client_id", id);
            result.put("live_client_binding_verified", true);
            return result;
        }
        var payload=new LinkedHashMap<>(args);payload.remove("transport");payload.remove("client_id");if(!Set.of("view","fields","snapshot_id","table","columns","wait_timeout_ms","operation_timeout_s").containsAll(payload.keySet()))throw new IllegalArgumentException("Direct observation accepts only view/fields/snapshot_id/table/columns/wait_timeout_ms/operation_timeout_s; max_depth/group/only_visible/endpoint/delta/pagination are Vanessa options");if("table".equals(payload.get("view"))){required(payload,"table");validateColumns(payload.get("columns"));}else if(payload.containsKey("table")||payload.containsKey("columns"))throw new IllegalArgumentException("table/columns require view=table");DirectClientTiming.validate(payload);if(payload.containsKey("wait_timeout_ms")){if(payload.containsKey("snapshot_id"))throw new IllegalArgumentException("Saved details do not wait");}payload.put("operation",payload.containsKey("snapshot_id")?"details":"observe");var result=pipe(id).call(payload);result.put("client_id",id);result.put("live_client_binding_verified",true);return result;
    }
    private Pipe pipe(String id){var pipe=PIPES.get(id);if(pipe==null||!pipe.available())throw new IllegalStateException("Direct pipe unavailable after restart/disconnect; do not replay unknown actions");return pipe;}
    /** Interrupt only the Python process retained by this client owner. Cleanup verifies the 1C PID separately. */
    static void abortProtocol(String id) {
        Pipe owned=PIPES.get(id);
        if(owned!=null)owned.process.destroyForcibly();
    }
    private static void checkCancellation(CancellationToken cancellation) {
        if(cancellation.isCancelled())throw new CancellationException("Owned client cancellation requested");
    }
    public Map<String,Object> act(Map<String,Object> args)throws Exception {
        String id=required(args,"client_id");
        dir(id);
        synchronized (lock(id)) {
            return reserveAction(id, args);
        }
    }
    private Map<String,Object> reserveAction(String id, Map<String,Object> args)throws Exception {
        String key=required(args,"idempotency_key");var state=load(id);if(!"running".equals(state.get("state")))throw new IllegalStateException("Direct client is not running");
        var payload=new LinkedHashMap<>(args);payload.keySet().removeAll(Set.of("transport","client_id","idempotency_key"));
        String driver=Objects.toString(state.getOrDefault("driver","direct"));
        if(payload.containsKey("driver")&&!driver.equals(payload.get("driver")))throw new IllegalArgumentException("Driver differs from the original owned client");
        if(driver.equals("testpilot"))payload.put("driver",driver);
        validateAction(payload);verifyTarget(state);pipe(id);payload.put("operation","batch".equals(payload.get("action"))?"batch":"action");
        var journal=journal(id);var claim=journal.claim(key,payload);var record=claim.record();String operation=String.valueOf(record.get("operation_id"));
        if(!claim.created()){if(record.get("result") instanceof Map<?,?>)return present(recovery(id,journal.result(operation)),payload,operation);if(record.get("job_id") instanceof String job)return Map.of("job_id",job,"client_id",id,"operation_id",operation,"next_tool","edt_operation_status","reused",true);return recovery(id,journal.result(operation));}
        CountDownLatch submitted=new CountDownLatch(1);var armed=new java.util.concurrent.atomic.AtomicBoolean();String job;
        try{job=BackgroundJobRegistry.getInstance().startJob("test-client-action",publish->{
            submitted.await();
            publish.accept(Map.of("stage", "checking_client"));
            if (!armed.get()) {
                return JSON.toJson(correlatedResult(recovery(id, notDispatched("Operation reservation was not persisted")),
                        payload, operation));
            }
            publish.accept(Map.of("stage", "running_client_action"));
            var result = dispatch(id, payload);
            var progress = AgentBrief.select(result, "stage", "reason", "wait");
            progress.putIfAbsent("stage", Boolean.TRUE.equals(result.get("success")) ? "client_action_completed"
                    : "client_action_stopped");
            publish.accept(progress);
            var completed=journal.read(operation);completed.put("result",result);completed.put("state",Boolean.TRUE.equals(result.get("outcome_unknown"))?"outcome_unknown":Boolean.TRUE.equals(result.get("success"))?"completed":"failed");journal.write(operation,completed);return JSON.toJson(correlatedResult(recovery(id,result),payload,operation));
        });record.put("job_id",job);journal.write(operation,record);armed.set(true);}finally{submitted.countDown();}
        return Map.of("job_id",job,"client_id",id,"operation_id",operation,"next_tool","edt_operation_status");
    }
    private Map<String,Object> dispatch(String id, Map<String,Object> payload) {
        Pipe target;
        synchronized (lock(id)) {
            try {
                var state = load(id);
                if (!"running".equals(state.get("state"))) {
                    return notDispatched("Owned TestClient was stopped before dispatch");
                }
                verifyTarget(state);
                target = pipe(id);
            } catch (Exception unavailable) {
                return notDispatched("Live client binding or transport changed before dispatch");
            }
        }
        try {
            return target.call(payload);
        } catch (Exception unavailable) {
            return Map.of("success", false, "outcome_unknown", true, "state", "outcome_unknown",
                    "message", "TestClient action outcome is unknown; inspect this operation, never replay it");
        }
    }
    private static Map<String,Object> notDispatched(String message) {
        return Map.of("success", false, "outcome_unknown", false, "action_dispatched", false,
                "retry_safe", true, "state", "rejected", "message", message);
    }
    private static Map<String,Object> recovery(String id, Map<String,Object> result) {
        if (!Boolean.TRUE.equals(result.get("outcome_unknown")) && !Boolean.TRUE.equals(result.get("retry_safe"))) {
            return result;
        }
        var response = new LinkedHashMap<>(result);
        boolean unknown = Boolean.TRUE.equals(result.get("outcome_unknown"));
        response.put("retry_safe", !unknown);
        response.put("recovery", unknown ? "inspect_effect" : "new_operation_after_client_ready");
        response.put("next_call", Map.of("tool", "edt_test_client", "arguments",
                Map.of("action", "status", "client_id", id)));
        return response;
    }
    private static final Set<String> TABLE_ACTIONS=Set.of("table_read","table_select","table_add","table_set");
    private static final Set<String> TABLE_FIELDS=Set.of("table","columns","row_match","cells","max_rows","offset","expect_count","expect_rows");
    private static void textMap(Object value,String name){
        if(!(value instanceof Map<?,?> map)||map.isEmpty()||map.size()>8||map.entrySet().stream().anyMatch(e->!(e.getKey() instanceof String key)||key.isBlank()||key.length()>128||!(e.getValue() instanceof String text)||text.length()>4096))throw new IllegalArgumentException(name+" requires 1..8 named text values");
    }
    private static int boundedInt(Object value,String name,int min,int max){
        if(!(value instanceof Number n))throw new IllegalArgumentException(name+" must be an integer");
        try{int result=new java.math.BigDecimal(n.toString()).intValueExact();if(result<min||result>max)throw new ArithmeticException();return result;}catch(ArithmeticException e){throw new IllegalArgumentException(name+" is outside bounds");}
    }
    private static void validateColumns(Object value){
        if(!(value instanceof List<?> cols)||cols.isEmpty()||cols.size()>8||new HashSet<>(cols).size()!=cols.size()||cols.stream().anyMatch(v->!(v instanceof String name)||name.isBlank()||name.length()>128))throw new IllegalArgumentException("columns requires 1..8 unique element names");
    }
    private static void validateTable(Map<String,Object> args,String action){
        String table=required(args,"table");if(table.length()>128)throw new IllegalArgumentException("Table name exceeds limit");
        if(action.equals("table_read")){
            validateColumns(args.get("columns"));
            if(args.containsKey("cells"))throw new IllegalArgumentException("table_read does not write cells");
            if(args.containsKey("row_match"))textMap(args.get("row_match"),"row_match");
            if(args.containsKey("max_rows"))boundedInt(args.get("max_rows"),"max_rows",1,50);
            if(args.containsKey("offset"))boundedInt(args.get("offset"),"offset",0,1000);
            if(args.containsKey("expect_count"))boundedInt(args.get("expect_count"),"expect_count",0,1000);
            if(args.containsKey("expect_rows")){
                if(!(args.get("expect_rows") instanceof List<?> rows)||rows.size()>50)throw new IllegalArgumentException("expect_rows requires up to50 rows");
                for(Object row:rows){textMap(row,"expect_rows");if(!((Map<?,?>)row).keySet().equals(new HashSet<>((List<?>)args.get("columns"))))throw new IllegalArgumentException("Expected row keys must match columns exactly");}
            }
        }else{
            if(args.keySet().stream().anyMatch(k->Set.of("columns","max_rows","offset","expect_count","expect_rows").contains(k)))throw new IllegalArgumentException("Read options require table_read");
            if(action.equals("table_add")){if(args.containsKey("row_match"))throw new IllegalArgumentException("table_add does not select an existing row");}
            else textMap(args.get("row_match"),"row_match");
            if(action.equals("table_select")){if(args.containsKey("cells"))throw new IllegalArgumentException("table_select does not write cells");}
            else {textMap(args.get("cells"),"cells");if(((Map<?,?>)args.get("cells")).values().stream().anyMatch(v->"".equals(v)))throw new IllegalArgumentException("Empty table-cell writes are not supported; native null cannot prove cleared text");}
        }
        if(args.keySet().stream().anyMatch(k->Set.of("element","value","navigation_link","steps").contains(k)))throw new IllegalArgumentException("Field does not apply to table action");
    }
    public static void validateAction(Map<String,Object> args){
        if(JSON.toJson(args).getBytes(StandardCharsets.UTF_8).length>128*1024)throw new IllegalArgumentException("Action exceeds 128 KiB");
        if(TestPilotActionContract.driver(args).equals("testpilot")){TestPilotActionContract.validateAction(args);return;}
        var allowed=new HashSet<>(Set.of("driver","action","expected_window","expected_form","snapshot_id","element","value","navigation_link","expect","steps","wait_timeout_ms","operation_timeout_s","response_mode"));allowed.addAll(TABLE_FIELDS);
        if(!allowed.containsAll(args.keySet()))throw new IllegalArgumentException("Unsupported direct action field");
        if(!(args.get("expected_window") instanceof String window)||window.length()>1024)throw new IllegalArgumentException("Exact expected_window is required");required(args,"snapshot_id");String action=required(args,"action");
        DirectClientTiming.validate(args);
        if(args.containsKey("response_mode")&&!Set.of("full","summary").contains(args.get("response_mode")))throw new IllegalArgumentException("response_mode must be full or summary");
        if(args.containsKey("expected_form")&&!(args.get("expected_form") instanceof String))throw new IllegalArgumentException("expected_form must be text");
        if(action.equals("batch")){
            if(!Set.of("driver","action","expected_window","expected_form","snapshot_id","steps","response_mode","operation_timeout_s").containsAll(args.keySet()))throw new IllegalArgumentException("Batch-level fields do not execute actions; use explicit steps");
            if(!(args.get("steps") instanceof List<?> steps)||steps.isEmpty()||steps.size()>16)throw new IllegalArgumentException("Batch requires 1..16 steps");
            for(Object item:steps){if(!(item instanceof Map<?,?> map))throw new IllegalArgumentException("Invalid batch step");var step=new LinkedHashMap<String,Object>();map.forEach((k,v)->step.put(String.valueOf(k),v));if(step.containsKey("driver")||step.containsKey("operation_timeout_s")||step.containsKey("snapshot_id")||step.containsKey("response_mode")||step.containsKey("steps")||"batch".equals(step.get("action")))throw new IllegalArgumentException("Unsupported direct batch step");step.put("snapshot_id",args.get("snapshot_id"));step.put("operation_timeout_s",DirectClientTiming.seconds(args));validateAction(step);}return;
        }
        if(TABLE_ACTIONS.contains(action))validateTable(args,action);
        else{
            if(!Set.of("open","close","input","command","wait").contains(action))throw new IllegalArgumentException("Unsupported direct action");
            if(args.keySet().stream().anyMatch(TABLE_FIELDS::contains)||args.containsKey("steps")||args.containsKey("navigation_link")&&!action.equals("open")||args.containsKey("value")&&!action.equals("input")||args.containsKey("element")&&!Set.of("input","command").contains(action))throw new IllegalArgumentException("Field does not apply to this direct action");
            if(action.equals("open")){String link=required(args,"navigation_link");if(!link.matches("e1cib/(list|app|data)/[^\\s\\x00-\\x1f]+")||link.length()>2048)throw new IllegalArgumentException("Use an in-base navigation link");}
            if(Set.of("input","command").contains(action))required(args,"element");
            if(action.equals("input")&&(!(args.get("value") instanceof String text)||text.length()>4096))throw new IllegalArgumentException("Input requires text up to 4096 characters");
        }
        if("wait".equals(action)&&args.get("expect") instanceof Map<?,?> e&&e.containsKey("window")&&!window.equals(e.get("window")))throw new IllegalArgumentException("Wait window conditions conflict");
        if(args.get("expect") instanceof Map<?,?> e&&e.containsKey("elements")){
            if(!(e.get("elements") instanceof Map<?,?> elements)||elements.isEmpty()||elements.size()>16)throw new IllegalArgumentException("expect.elements requires 1..16 exact names");
            for(var entry:elements.entrySet())if(!(entry.getKey() instanceof String name)||name.isBlank()||name.length()>128||!(entry.getValue() instanceof Map<?,?> states)||states.isEmpty()||!Set.of("visible","enabled","readonly").containsAll(states.keySet())||states.values().stream().anyMatch(v->!(v instanceof Boolean)))throw new IllegalArgumentException("Element conditions require exact boolean visible/enabled/readonly states");
        }
        if(args.containsKey("expect")){if(!(args.get("expect") instanceof Map<?,?> expected)||!Set.of("window","fields","elements").containsAll(expected.keySet())||expected.isEmpty())throw new IllegalArgumentException("Invalid expect");if(expected.containsKey("window")&&!(expected.get("window") instanceof String))throw new IllegalArgumentException("Expected window must be text");if(expected.containsKey("fields")){if(!(expected.get("fields") instanceof Map<?,?> fields)||fields.isEmpty()||fields.size()>16||fields.entrySet().stream().anyMatch(e->!(e.getKey() instanceof String)||!(e.getValue() instanceof String)))throw new IllegalArgumentException("Expected fields must be 1..16 exact text values");}}
    }
    // Ported with TaskSessionService. Full and summary replies retain the original operation identity.
    static Map<String,Object> correlatedResult(Map<String,Object> full,Map<String,Object> request,String operation){
        var out=new LinkedHashMap<>(present(full,request,operation));
        out.put("operation_id",operation);
        return out;
    }
    static Map<String,Object> present(Map<String,Object> full,Map<String,Object> request,String operation){
        if(!"summary".equals(request.get("response_mode")))return full;
        var out=new LinkedHashMap<String,Object>();
        for(String key:List.of("success","state","outcome_unknown","action_dispatched","postcondition_verified","message","reason","stage","failed_step_index","wait","retry_safe","recovery","next_call"))if(full.containsKey(key))out.put(key,full.get(key));
        out.put("operation_id",operation);out.put("details_tool","edt_test_client");out.put("details_action","result");
        Object results=full.get("results");var steps=new ArrayList<Map<String,Object>>();
        List<?> entries="batch".equals(request.get("action"))?(results instanceof List<?> list?list:List.of()):List.of(full);
        for(Object entry:entries)if(entry instanceof Map<?,?> step){var summary=new LinkedHashMap<String,Object>();for(String key:List.of("step_index","action","success","state","action_dispatched","postcondition_verified","snapshot_id","wait"))if(step.containsKey(key))summary.put(key,step.get(key));if(!"batch".equals(request.get("action"))){summary.putIfAbsent("step_index",0);summary.putIfAbsent("action",request.get("action"));}steps.add(summary);}
        out.put("steps",steps);out.put("finished_steps",steps.size());out.put("passed_steps",steps.stream().filter(s->Boolean.TRUE.equals(s.get("success"))).count());out.put("verified_steps",steps.stream().filter(s->Boolean.TRUE.equals(s.get("postcondition_verified"))).count());if(request.get("steps") instanceof List<?> requested)out.put("total_steps",requested.size());else out.put("total_steps",1);
        if(out.get("failed_step_index")==null)for(var step:steps)if(!Boolean.TRUE.equals(step.get("success"))){out.put("failed_step_index",step.get("step_index"));break;}
        if(full.containsKey("window"))out.put("window",full.get("window"));
        if(full.containsKey("snapshot_id"))out.put("snapshot_id",full.get("snapshot_id"));return out;
    }
    public Map<String,Object> result(String id,String operation)throws Exception {
        load(id);
        if (!Files.isDirectory(dir(id).resolve("operations"), LinkOption.NOFOLLOW_LINKS)) {
            throw new IllegalStateException("No retained operations for this TestClient");
        }
        return recovery(id, journal(id).result(operation));
    }
    public Map<String,Object> stop(String id)throws Exception {
        dir(id);
        synchronized (lock(id)) {
            return stopOwnedClient(id);
        }
    }
    private Map<String,Object> stopOwnedClient(String id)throws Exception {
        var state=load(id);if(Boolean.TRUE.equals(state.get("cleaned")))return status(id);var pipe=PIPES.remove(id);if(pipe!=null)pipe.close();
        if(state.containsKey("pid")){
            var handle=ProcessHandle.of(((Number)state.get("pid")).longValue());
            if(handle.isPresent()&&handle.get().isAlive()){
                var owned=verifyProcess(state);
                Instant started=Instant.parse(state.get("process_started_at").toString());
                owned.destroy();
                if(!awaitClientExit(owned,started,4000)){
                    verifyProcess(state).destroyForcibly();
                    if(!awaitClientExit(owned,started,4000))throw new IllegalStateException("Owned TestClient termination is unconfirmed");
                }
            }
        }
        state.put("state","stopped");save(id,state);return status(id);
    }
    static boolean awaitClientExit(ProcessHandle process,Instant expected,long timeoutMillis)throws InterruptedException {
        long deadline=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        while(process.isAlive()){
            var actual=process.info().startInstant();
            if(actual.isPresent()&&!actual.get().equals(expected))return true;
            if(System.nanoTime()>=deadline)return false;
            Thread.sleep(20);
        }
        return true;
    }
    public Map<String,Object> cleanup(String id)throws Exception {
        Path folder = dir(id);
        synchronized (lock(id)) {
            var state = load(id);
            if (Boolean.TRUE.equals(state.get("cleaned"))) return status(id);
            stopOwnedClient(id);
            // The async action can still finish writing its receipt after the client exits.
            // Synchronize with that write and retain the same operation journal in place.
            synchronized (journal(id)) {
                return cleanupFiles(id, folder, load(id));
            }
        }
    }
    private Map<String,Object> cleanupFiles(String id, Path folder, Map<String,Object> state)throws Exception {
        List<Path> paths;try(var files=Files.walk(folder)){paths=files.limit(300).toList();}if(paths.size()>=300)throw new IllegalStateException("Unexpected client storage; preserve for review");
        Path operations = folder.resolve("operations");
        Path worker = folder.resolve("worker");
        var knownDirectories = new HashSet<>(Set.of(folder, worker, operations));
        if (state.get("worker_files_sha256") instanceof Map<?,?> hashes) {
            for (Object name : hashes.keySet()) {
                Path parent = worker.resolve(String.valueOf(name)).normalize().getParent();
                while (parent != null && parent.startsWith(worker) && knownDirectories.add(parent)) {
                    parent = parent.getParent();
                }
            }
        }
        for(Path file:paths){
            if(Files.isSymbolicLink(file)||!file.toRealPath().startsWith(folder.toRealPath()))throw new IllegalStateException("Client storage changed; preserve for review");
            if (Files.isDirectory(file)) {
                if (!knownDirectories.contains(file)) {
                    throw new IllegalStateException("Unknown owned-client directory; preserve for review");
                }
                continue;
            }
            if (!Files.isRegularFile(file)) throw new IllegalStateException("Unknown owned-client resource; preserve for review");
            String relative=folder.relativize(file).toString().replace('\\','/');
            if(relative.startsWith("worker/")){
                String name=relative.substring(7);if(Files.size(file)>1024*1024)throw new IllegalStateException("Owned worker size changed");if(!(state.get("worker_files_sha256") instanceof Map<?,?> hashes)||!Objects.equals(hashes.get(name),HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)))))throw new IllegalStateException("Owned worker changed; preserve for review: "+name);
            }else if(!Set.of("client.json","client.tmp","worker.log","client.log","process.log").contains(relative)&&!relative.matches("operations/[a-f0-9]{64}\\.(json|tmp)"))throw new IllegalStateException("Unknown owned-client file; preserve for review");
        }
        var removed = new ArrayList<String>();
        for (Path file : paths.stream().sorted(Comparator.reverseOrder()).toList()) {
            if (!file.equals(folder) && !file.equals(folder.resolve("client.json")) && !file.startsWith(operations)) {
                deleteOwned(file);
                removed.add(folder.relativize(file).toString().replace('\\', '/'));
            }
        }
        for (String field : List.of("worker_files_sha256", "pid", "process_started_at", "worker_pid", "worker_started_at")) {
            state.remove(field);
        }
        state.put("state", "cleaned");
        state.put("cleaned", true);
        state.put("ui_ready", false);
        state.put("operations_retained", true);
        save(id, state);
        JOURNALS.remove(id);
        var result = status(id);
        result.put("removed_resources", removed);
        return result;
    }
    private static void deleteOwned(Path file)throws Exception{
        for(int attempt=0;;attempt++)try{Files.deleteIfExists(file);return;}catch(java.nio.file.FileSystemException locked){if(attempt>=20)throw locked;Thread.sleep(100);}
    }
    static boolean pythonEnvironmentInUse(String environmentId){
        try{var service=new DirectTestClientService();try(var paths=Files.list(service.root)){
            for(Path path:paths.filter(Files::isDirectory).toList()){
                var state=loadState(path);if(!environmentId.equals(state.get("environment_id")))continue;
                if(!Set.of("stopped","cleaned").contains(state.get("state")))return true;
                if(state.get("worker_pid") instanceof Number pid){var process=ProcessHandle.of(pid.longValue());if(process.isPresent()&&process.get().isAlive()&&process.get().info().startInstant().map(Instant::toString).orElse("").equals(state.get("worker_started_at")))return true;}
            }
        }return false;}catch(Exception unavailable){return true;}
    }
    public static void shutdown(){
        for(var pipe:PIPES.values())pipe.close();PIPES.clear();
        try{var service=new DirectTestClientService();try(var dirs=Files.list(service.root)){for(Path path:dirs.filter(Files::isDirectory).toList())try{service.stop(path.getFileName().toString());}catch(Exception preserved){/* Keep ownership evidence; never terminate a different process. */}}}catch(Exception preserved){}
    }
    private static final class Pipe implements AutoCloseable {
        final Process process;final ExecutorService reader;final InputStream input;volatile boolean closed;
        Pipe(Path python,Path script,Path directory,Path runtimeTemp)throws Exception {
            var builder=new ProcessBuilder(python.toString(),"-I","-B","-u",script.toString());builder.directory(directory.toFile());builder.environment().clear();builder.environment().putAll(RunnerEnvironment.isolated(System.getenv()));if(runtimeTemp!=null){builder.environment().put("TEMP",runtimeTemp.toString());builder.environment().put("TMP",runtimeTemp.toString());}builder.redirectError(directory.resolve("worker.log").toFile());process=builder.start();input=process.getInputStream();reader=Executors.newSingleThreadExecutor(r->{Thread t=new Thread(r,"bridge-test-client-pipe");t.setDaemon(true);return t;});
        }
        synchronized Map<String,Object> call(Map<String,Object> request)throws Exception {
            if(closed||!process.isAlive())throw new IllegalStateException("Direct worker disconnected");byte[] bytes=JSON.toJson(request).getBytes(StandardCharsets.UTF_8);if(bytes.length>128*1024)throw new IllegalArgumentException("Direct request exceeds limit");
            try{
            process.getOutputStream().write(bytes);process.getOutputStream().write('\n');process.getOutputStream().flush();
            Future<String> reply=reader.submit(()->{var out=new ByteArrayOutputStream();for(int n;(n=input.read())!=-1;){if(n=='\n')return out.toString(StandardCharsets.UTF_8);if(out.size()>=256*1024)throw new IOException("Direct reply exceeds limit");out.write(n);}throw new EOFException("Direct worker closed");});
            @SuppressWarnings("unchecked") Map<String,Object> value=JSON.fromJson(reply.get(DirectClientTiming.replySeconds(request),TimeUnit.SECONDS),LinkedHashMap.class);if(value==null)throw new IOException("Invalid worker result");if("outcome_unknown".equals(value.get("state"))||"transport_failed".equals(value.get("state")))close();return value;}catch(Exception unavailable){close();throw unavailable;}
        }
        boolean available(){return !closed&&process.isAlive();}
        public void close(){closed=true;process.destroy();try{input.close();process.getOutputStream().close();if(!process.waitFor(3,TimeUnit.SECONDS))process.destroyForcibly();}catch(InterruptedException interrupted){Thread.currentThread().interrupt();}catch(IOException ignored){}reader.shutdownNow();}
    }
}

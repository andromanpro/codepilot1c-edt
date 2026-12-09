// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.agent.worker;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.eclipse.core.resources.IProject;
import com.codepilot1c.core.edt.development.TaskSessionService;
import com.codepilot1c.core.edt.development.UiRunService;
import com.codepilot1c.core.edt.development.TestPilotActionContract;
import com.codepilot1c.core.tools.AbstractTool;
import com.codepilot1c.core.tools.ToolExecutionContext;
import com.codepilot1c.core.tools.ToolMeta;
import com.codepilot1c.core.tools.ToolParameters;
import com.codepilot1c.core.tools.ToolResult;
import com.codepilot1c.core.tools.development.EdtUiRunTool;
import com.codepilot1c.core.tools.workspace.BackgroundJobRegistry;
import com.codepilot1c.runtime.agent.CancellationToken;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Worker-owned UI cases use the durable native UI runner and retain their primary receipts. */
@ToolMeta(name="edt_ui_run",category="qa",mutating=true)
final class WorkerUiRunTool extends AbstractTool {
    @FunctionalInterface interface ServiceFactory { UiRunService open() throws Exception; }
    private static final Gson JSON = new Gson();
    private final PreparedWorkerTask task;
    private final String owner;
    private final Supplier<IProject> target;
    private final ServiceFactory services;
    private final Map<String,JsonObject> receipts = new LinkedHashMap<>();
    private JsonObject unresolved;
    private JsonObject expectedDelivery;
    private String sourceProject;
    private long sourceRevision;

    WorkerUiRunTool(PreparedWorkerTask task,String owner,Supplier<IProject> target) {
        this(task,owner,target,UiRunService::workspace);
    }

    WorkerUiRunTool(PreparedWorkerTask task,String owner,Supplier<IProject> target,ServiceFactory services) {
        this.task=task;
        this.owner=owner;
        this.target=target;
        this.services=services;
        this.expectedDelivery=task.expectedDelivery();
    }

    static JsonObject policy(JsonObject assignment,Set<String> tools,boolean hasParent) {
        if(!tools.contains("edt_ui_run")) {
            if(assignment.has("ui_execution"))throw new IllegalArgumentException("UI policy requires edt_ui_run");
            return null;
        }
        if(!assignment.has("ui_execution")||!assignment.get("ui_execution").isJsonObject())throw new IllegalArgumentException("Assigned UI execution policy required");
        JsonObject policy=assignment.getAsJsonObject("ui_execution").deepCopy();
        Set<String> required=Set.of("target","base_uuid","cases","windows","operation_timeout_s","readiness_timeout_s");
        Set<String> allowed=new java.util.HashSet<>(required);allowed.addAll(Set.of("driver","forms","test_user"));
        if(!policy.keySet().containsAll(required)||!allowed.containsAll(policy.keySet()))throw new IllegalArgumentException("UI execution policy fields differ from the contract");
        String driver=TestPilotActionContract.driver(JSON.fromJson(policy,Map.class));
        com.codepilot1c.core.edt.development.TestClientAccess.requestedUser(JSON.fromJson(policy,Map.class));
        if(policy.has("forms")&&!driver.equals("testpilot"))throw new IllegalArgumentException("Assigned forms require the TestPilot driver");
        if(driver.equals("testpilot")) {
            Set<String> forms=PreparedWorkerTask.strings(policy,"forms",32);
            if(forms.isEmpty()||forms.stream().anyMatch(form->form.length()>512))throw new IllegalArgumentException("Assigned TestPilot forms required (max512 characters each)");
        }
        String target=PreparedWorkerTask.text(policy,"target");
        if(!Set.of("task","parent").contains(target)||target.equals("parent")&&!hasParent)throw new IllegalArgumentException("UI target is outside the assignment");
        String uuid=PreparedWorkerTask.text(policy,"base_uuid");
        if(!UUID.fromString(uuid).toString().equals(uuid))throw new IllegalArgumentException("Canonical UI base identity required");
        if(PreparedWorkerTask.strings(policy,"cases",32).isEmpty()||windows(policy).isEmpty())throw new IllegalArgumentException("Assigned UI cases and windows required");
        for(String field:Set.of("operation_timeout_s","readiness_timeout_s")) {
            if(!policy.get(field).isJsonPrimitive()||!policy.get(field).getAsJsonPrimitive().isNumber())throw new IllegalArgumentException("UI timeout must be numeric");
            int seconds=policy.get(field).getAsBigDecimal().intValueExact();
            int minimum=field.equals("operation_timeout_s")?5:10;
            int maximum=field.equals("operation_timeout_s")?300:180;
            if(seconds<minimum||seconds>maximum)throw new IllegalArgumentException("Assigned UI timeout exceeds native limits");
        }
        return policy;
    }

    private static Set<String> windows(JsonObject policy) {
        if (!policy.has("windows") || !policy.get("windows").isJsonArray()
                || policy.getAsJsonArray("windows").size() > 32) throw new IllegalArgumentException("Bounded assigned window titles required");
        Set<String> titles = new java.util.LinkedHashSet<>();
        for (var value : policy.getAsJsonArray("windows")) {
            if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString() || value.getAsString().length() > 1024
                    || !titles.add(value.getAsString())) throw new IllegalArgumentException("Unique exact window titles required");
        }
        return Set.copyOf(titles);
    }

    @Override public String getDescription() {
        return "Run an assigned UI case on the architect-pinned test base with driver="
                +(task.uiExecution().has("driver")?task.uiExecution().get("driver").getAsString():"direct")+". "
                +"Supply case_name, idempotency_key and 1..16 explicit semantic steps. The host supplies project, base, driver, budgets and final screenshots. "
                +"Only assigned windows/forms are allowed. TestPilot supports exact expected_form for changing captions, sheet_assert, named captures and saved-document navigation within the batch. "
                +"The same key observes its original attempt. Owned work and cleanup settle before return. "
                +"Unknown business results return control to the architect. UI receipts and screenshots survive cleanup.";
    }

    @Override public String getParameterSchema() {
        JsonObject source=JsonParser.parseString(new EdtUiRunTool().getParameterSchema()).getAsJsonObject();
        JsonObject properties=new JsonObject();
        properties.add("idempotency_key",source.getAsJsonObject("properties").get("idempotency_key").deepCopy());
        String driver=task.uiExecution().has("driver")?task.uiExecution().get("driver").getAsString():"direct";
        properties.add("steps",EdtUiRunTool.stepsSchema(driver));
        JsonObject selected=new JsonObject();
        selected.addProperty("type","string");
        selected.add("enum",task.uiExecution().get("cases").deepCopy());
        properties.add("case_name",selected);
        JsonObject schema=new JsonObject();
        schema.addProperty("type","object");
        schema.addProperty("additionalProperties",false);
        schema.add("properties",properties);
        schema.add("required",JsonParser.parseString("[\"case_name\",\"idempotency_key\",\"steps\"]"));
        return schema.toString();
    }

    Map<String,Object> request(Map<String,Object> input) throws IOException {
        if(!input.keySet().equals(Set.of("case_name","idempotency_key","steps")))throw new IllegalArgumentException("Worker UI fields exceed the assigned contract");
        JsonObject policy=task.uiExecution();
        if(!PreparedWorkerTask.strings(policy,"cases",32).contains(input.get("case_name")))throw new IllegalArgumentException("UI case is outside the assignment");
        if(!(input.get("idempotency_key") instanceof String idempotency)||idempotency.isBlank()||idempotency.length()>256)throw new IllegalArgumentException("Bounded UI idempotency key required");
        IProject project=target.get();
        java.nio.file.Path expected=policy.get("target").getAsString().equals("parent")?task.parent():task.project();
        if(project==null||!project.isOpen()||!project.exists()||project.getLocation()==null
                ||!expected.equals(project.getLocation().toFile().toPath().toRealPath()))throw new IllegalArgumentException("Assigned UI project identity changed");
        Map<String,Object> request=new LinkedHashMap<>();
        request.put("project",project.getName());
        request.put("base_uuid",policy.get("base_uuid").getAsString());
        request.put("idempotency_key","worker:"+TaskSessionService.fingerprint(java.util.List.of(owner,input.get("case_name"),idempotency,revisionKey())));
        request.put("steps",input.get("steps"));
        request.put("capture","final_and_failure");
        request.put("auto_cleanup",true);
        request.put("operation_timeout_s",policy.get("operation_timeout_s").getAsInt());
        request.put("readiness_timeout_s",policy.get("readiness_timeout_s").getAsInt());
        if(policy.has("driver"))request.put("driver",policy.get("driver").getAsString());
        if(policy.has("test_user"))request.put("test_user",policy.get("test_user").getAsString());
        request=UiRunService.validate(request);
        Set<String> windows=windows(policy);
        Set<String> forms=policy.has("forms")?PreparedWorkerTask.strings(policy,"forms",32):Set.of();
        boolean testpilot="testpilot".equals(request.get("driver"));
        for(Object step:(java.util.List<?>)request.get("steps")) {
            Map<String,Object> action=TaskSessionService.object(step);
            if(action.containsKey("expected_window")&&!windows.contains(action.get("expected_window")))throw new IllegalArgumentException("UI window is outside the assignment");
            if(testpilot&&action.containsKey("expected_form")&&!forms.contains(action.get("expected_form")))throw new IllegalArgumentException("UI form is outside the assignment");
            Map<String,Object> expect=TaskSessionService.object(action.get("expect"));
            if(expect.containsKey("window")&&!windows.contains(expect.get("window")))throw new IllegalArgumentException("Expected UI window is outside the assignment");
            if(testpilot&&expect.containsKey("form")&&!forms.contains(expect.get("form")))throw new IllegalArgumentException("Expected UI form is outside the assignment");
        }
        return request;
    }

    @Override protected CompletableFuture<ToolResult> doExecute(ToolParameters parameters) {
        return doExecute(parameters,ToolExecutionContext.unscoped(),CancellationToken.none());
    }

    @Override protected CompletableFuture<ToolResult> doExecute(ToolParameters parameters,ToolExecutionContext context,CancellationToken token) {
        CancellationToken cancellation=token==null?CancellationToken.none():token;
        final Map<String,Object> request;
        try { request=request(parameters.getRaw()); }
        catch(Exception rejected) { return CompletableFuture.completedFuture(ToolResult.failure("Worker UI arguments exceed the assignment")); }
        return CompletableFuture.supplyAsync(()->run(parameters.requireString("case_name"),request,cancellation))
                .thenCompose(result->result);
    }

    private CompletableFuture<ToolResult> run(String caseName,Map<String,Object> request,CancellationToken cancellation) {
        UiRunService service=null;
        UiRunService.RequestIdentity identity=null;
        JsonObject pin;
        synchronized(this){pin=expectedDelivery==null?null:expectedDelivery.deepCopy();}
        try {
            if(cancellation.isCancelled())throw new CancellationException("Worker cancelled before UI reservation");
            JsonObject before=observeDelivery(pin,cancellation,"worker-ui-before");
            if(before!=null&&before.has("configuration_kind")&&"extension".equals(PreparedWorkerTask.text(before,"configuration_kind"))
                    &&"parent".equals(task.uiExecution().get("target").getAsString())){
                if(!request.get("project").equals(PreparedWorkerTask.text(before,"runtime_project")))
                    throw new IOException("Assigned UI application is not the delivered extension's parent");
                request.put("extension_project",PreparedWorkerTask.text(before,"project"));
                request.put("expected_delivery",JSON.fromJson(pin,Map.class));
            }
            service=services.open();
            identity=UiRunService.requestIdentity(request);
            Map<String,Object> started=service.start(request);
            if(!identity.id().equals(started.get("ui_run_id")))throw new IllegalStateException("UI run identity changed");
            if(Boolean.TRUE.equals(started.get("terminal"))) {
                return CompletableFuture.completedFuture(collect(caseName,service,identity,pin,before,cancellation));
            }
            UiRunService ownedService=service;
            UiRunService.RequestIdentity ownedIdentity=identity;
            var completion=BackgroundJobRegistry.getInstance().completion((String)started.get("job_id"))
                    .orElseThrow(()->new IllegalStateException("Original UI job is unavailable"));
            var registration=cancellation.onCancel(()->{
                try { ownedService.cancel(ownedIdentity.id()); }
                catch(Exception unavailable) { markUnsettled(ownedIdentity,"cancellation_receipt_unavailable"); }
            });
            return completion.handleAsync((job,failure)->{
                try(registration) {
                    if(failure!=null) return unsettled(ownedIdentity);
                    return collect(caseName,ownedService,ownedIdentity,pin,before,cancellation);
                } catch(Exception unavailable) {
                    return unsettled(ownedIdentity);
                }
            });
        } catch(Exception failure) {
            if(identity!=null) {
                try {
                    if(service.hasReservation(identity)) return CompletableFuture.completedFuture(unsettled(identity));
                } catch(Exception unavailable) {
                    return CompletableFuture.completedFuture(unsettled(identity));
                }
            }
            return CompletableFuture.completedFuture(ToolResult.failure("Worker UI failed; inspect the original UI receipt before dependent work"));
        }
    }

    private ToolResult collect(String caseName,UiRunService service,UiRunService.RequestIdentity identity,
            JsonObject pin,JsonObject before,CancellationToken cancellation)throws Exception {
        Map<String,Object> result=service.status(identity.id());
        if(!Boolean.TRUE.equals(result.get("terminal")))return unsettled(identity);
        Map<String,Object> primary=service.details(identity.id());
        if(!identity.sha256().equals(primary.get("request_sha256")))return unsettled(identity);
        JsonObject receipt=JSON.toJsonTree(Map.of("case_name",caseName,"ui_run_id",identity.id(),
                "request_sha256",identity.sha256(),"receipt_sha256",TaskSessionService.fingerprint(primary))).getAsJsonObject();
        if(pin!=null&&Boolean.TRUE.equals(result.get("test_passed"))) {
            JsonObject after=observeDelivery(pin,cancellation,"worker-ui-after");
            receipt.add("expected_delivery",pin);
            receipt.add("delivery_before",before);
            receipt.add("delivery_after",after);
        }
        synchronized(this) {
            receipts.remove(caseName);
            if(Boolean.TRUE.equals(result.get("outcome_unknown"))||!Boolean.TRUE.equals(result.get("cleanup_verified"))
                    ||Boolean.FALSE.equals(result.get("session_closed")))unresolved=receipt.deepCopy();
            else if(Boolean.TRUE.equals(result.get("test_passed")))receipts.put(caseName,receipt);
        }
        JsonObject body=JSON.toJsonTree(result).getAsJsonObject();
        body.addProperty("case_name",caseName);
        if(needsReview())body.addProperty("requires_state_verification",true);
        return Boolean.TRUE.equals(result.get("test_passed"))&&!needsReview()
                ?ToolResult.success(body.toString(),body):ToolResult.failure(body.toString(),body);
    }

    private synchronized JsonObject markUnsettled(UiRunService.RequestIdentity identity,String reason) {
        unresolved=JSON.toJsonTree(Map.of("ui_run_id",identity.id(),"request_sha256",identity.sha256(),"reason",reason)).getAsJsonObject();
        return unresolved.deepCopy();
    }

    private ToolResult unsettled(UiRunService.RequestIdentity identity) {
        JsonObject evidence=markUnsettled(identity,"original_ui_operation_unsettled");
        evidence.addProperty("requires_state_verification",true);
        return ToolResult.failure("Worker UI failed; inspect the original UI receipt before dependent work",evidence);
    }

    synchronized void invalidate() { receipts.clear();sourceRevision++; }
    synchronized void expectedDelivery(JsonObject expected,String project) {
        if(!java.util.Objects.equals(expectedDelivery,expected))invalidate();
        expectedDelivery=expected==null?null:expected.deepCopy();
        sourceProject=project;
    }
    private synchronized String revisionKey() {
        return TaskSessionService.fingerprint(java.util.List.of(sourceRevision,expectedDelivery==null?Map.of():expectedDelivery));
    }
    private JsonObject observeDelivery(JsonObject pin,CancellationToken token,String purpose)throws Exception {
        if(pin==null)return null;
        if(sourceProject==null)throw new IllegalStateException("UI source project unavailable");
        var control=com.codepilot1c.core.edt.development.SourceReceipt.Control.none(purpose)
                .withFormat(com.codepilot1c.core.edt.development.SourceIdentity.read(pin,"source_sha256","source_identity").format())
                .withToken(token);
        Map<String,Object> current=new com.codepilot1c.core.edt.runtime.EdtDeliveryStateService()
                .observeWithSourceCheckpoint(sourceProject,Set.of(),control);
        var contract=com.codepilot1c.core.tools.workspace.YaxunitRunContract.delivery(JSON.fromJson(pin,Map.class));
        if(!com.codepilot1c.core.tools.workspace.YaxunitRunContract.verifyDelivery(contract,current).isEmpty())throw new IOException("Assigned UI delivery is no longer current");
        return JSON.toJsonTree(current).getAsJsonObject();
    }
    synchronized boolean needsReview() { return unresolved!=null; }
    synchronized JsonObject snapshot() {
        JsonObject result=new JsonObject();
        result.add("policy",task.uiExecution());
        result.addProperty("complete",!needsReview()&&receipts.keySet().equals(PreparedWorkerTask.strings(task.uiExecution(),"cases",32)));
        JsonArray saved=new JsonArray();
        receipts.values().forEach(receipt->saved.add(receipt.deepCopy()));
        result.add("receipts",saved);
        if(unresolved!=null)result.add("unresolved",unresolved.deepCopy());
        return result;
    }

    static void verify(JsonObject assignment,JsonObject verification) throws IOException {
        if(!assignment.has("ui_execution"))return;
        try {
            JsonObject ui=verification==null?null:verification.getAsJsonObject("ui_execution");
            if(ui==null||!ui.get("complete").getAsBoolean()||!assignment.get("ui_execution").equals(ui.get("policy")))throw new IOException("Assigned UI evidence incomplete");
            Set<String> assigned=PreparedWorkerTask.strings(assignment.getAsJsonObject("ui_execution"),"cases",32);
            Set<String> observed=new java.util.HashSet<>();
            for(var item:ui.getAsJsonArray("receipts")) {
                JsonObject receipt=item.getAsJsonObject();
                JsonObject expected=verification.getAsJsonObject("expected_delivery");
                if(expected!=null) {
                    if(!expected.equals(receipt.get("expected_delivery")))throw new IOException("UI source delivery differs from current assignment");
                    var contract=com.codepilot1c.core.tools.workspace.YaxunitRunContract.delivery(JSON.fromJson(expected,Map.class));
                    for(String checkpoint:java.util.List.of("delivery_before","delivery_after")) {
                        if(!receipt.has(checkpoint)||!com.codepilot1c.core.tools.workspace.YaxunitRunContract.verifyDelivery(
                                contract,JSON.fromJson(receipt.get(checkpoint),Map.class)).isEmpty())throw new IOException("UI delivery checkpoint is unverified");
                    }
                }
                if(!observed.add(PreparedWorkerTask.text(receipt,"case_name")))throw new IOException("Duplicate UI evidence");
                Map<String,Object> primary=UiRunService.workspace().details(PreparedWorkerTask.text(receipt,"ui_run_id"));
                if(!TaskSessionService.fingerprint(primary).equals(PreparedWorkerTask.text(receipt,"receipt_sha256"))
                        ||!java.util.Objects.equals(primary.getOrDefault("driver","direct"),assignment.getAsJsonObject("ui_execution").has("driver")?assignment.getAsJsonObject("ui_execution").get("driver").getAsString():"direct")
                        ||!java.util.Objects.equals(primary.get("request_sha256"),PreparedWorkerTask.text(receipt,"request_sha256"))
                        ||!java.util.Objects.equals(primary.get("base_uuid"),assignment.getAsJsonObject("ui_execution").get("base_uuid").getAsString())
                        ||!Boolean.TRUE.equals(primary.get("terminal"))||!Boolean.TRUE.equals(primary.get("test_passed"))
                        ||!Boolean.TRUE.equals(primary.get("cleanup_verified"))||Boolean.TRUE.equals(primary.get("outcome_unknown")))throw new IOException("UI primary receipt changed or unverified");
            }
            if(!observed.equals(assigned))throw new IOException("Assigned UI case coverage incomplete");
        } catch(IOException failure) { throw failure; }
        catch(Exception unavailable) { throw new IOException("UI primary evidence unavailable",unavailable); }
    }

    static void confirmReviewed(JsonObject verification) throws IOException {
        if(verification==null||!verification.has("ui_execution"))return;
        JsonObject ui=verification.getAsJsonObject("ui_execution");
        if(!ui.has("unresolved"))return;
        try {
            JsonObject unresolved=ui.getAsJsonObject("unresolved");
            String id=PreparedWorkerTask.text(unresolved,"ui_run_id");
            UiRunService service=UiRunService.workspace();
            if(unresolved.has("request_sha256")&&!PreparedWorkerTask.text(unresolved,"request_sha256")
                    .equals(service.details(id).get("request_sha256")))throw new IOException("Original UI request identity changed");
            Map<String,Object> live=service.status(id);
            if(!Boolean.TRUE.equals(live.get("terminal"))||!Boolean.TRUE.equals(live.get("cleanup_verified"))
                    ||Boolean.FALSE.equals(live.get("session_closed"))
                    ||Boolean.TRUE.equals(live.get("outcome_unknown"))&&!Boolean.TRUE.equals(live.get("outcome_reviewed"))) {
                throw new IOException("Original UI work, cleanup and business-outcome review remain pending");
            }
        } catch(IOException failure){throw failure;}
        catch(Exception unavailable){throw new IOException("Original UI cleanup evidence unavailable",unavailable);}
    }
}

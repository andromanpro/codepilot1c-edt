// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.agent.worker;

import static org.junit.Assert.*;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import com.codepilot1c.core.edt.development.TaskSessionService;
import com.codepilot1c.core.edt.development.UiRunService;
import com.codepilot1c.core.tools.ToolExecutionContext;
import com.codepilot1c.runtime.agent.CancellationSource;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

public class WorkerUiRunToolTest {
    @Rule public TemporaryFolder temporary=new TemporaryFolder();
    private EmbeddedWorkerBackendTest.Fixture fixture;
    private JsonObject specification;
    private Backend backend;
    private UiRunService service;
    private WorkerUiRunTool tool;

    @Before public void prepare()throws Exception {
        fixture=new EmbeddedWorkerBackendTest.Fixture(temporary);
        specification=fixture.spec("ui-owned");
        specification.add("allowed_tools",JsonParser.parseString("[\"edt_ui_run\",\"ask_architect\"]"));
        specification.getAsJsonObject("assignment").add("ui_execution",JsonParser.parseString("""
            {"target":"task","base_uuid":"11111111-1111-4111-8111-111111111111","cases":["positive","negative"],
             "windows":["Fixture"],"operation_timeout_s":25,"readiness_timeout_s":90}
            """));
        backend=new Backend();
        service=new UiRunService(temporary.newFolder().toPath(),backend);
        tool=new WorkerUiRunTool(new PreparedWorkerTask(specification),"worker-one",()->fixture.project,()->service);
    }

    private Map<String,Object> arguments(String caseName) {
        return new LinkedHashMap<>(Map.of("case_name",caseName,"idempotency_key","one",
                "steps",List.of(Map.of("action","wait","expected_window","Fixture","expect",Map.of("window","Fixture")))));
    }

    @Test public void schemaPublishesCasesAndStepsWithHostOwnedTargetAndCleanup()throws Exception {
        JsonObject schema=JsonParser.parseString(tool.getParameterSchema()).getAsJsonObject();
        assertEquals(java.util.Set.of("case_name","idempotency_key","steps"),schema.getAsJsonObject("properties").keySet());
        assertFalse(schema.get("additionalProperties").getAsBoolean());
        Map<String,Object> request=tool.request(arguments("positive"));
        assertEquals("LogicalProject",request.get("project"));
        assertEquals(true,request.get("auto_cleanup"));
        assertEquals("final_and_failure",request.get("capture"));
        assertEquals(25,((Number)request.get("operation_timeout_s")).intValue());
    }

    @Test public void workersCannotReplaceBaseCleanupOrCases()throws Exception {
        for(String field:List.of("base_uuid","project","client_id","ui_run_id","action","auto_cleanup","operation_timeout_s","driver")) {
            Map<String,Object> arguments=arguments("positive");
            arguments.put(field,"other");
            assertThrows(IllegalArgumentException.class,()->tool.request(arguments));
        }
        assertThrows(IllegalArgumentException.class,()->tool.request(arguments("unassigned")));
        var wrong=arguments("positive");
        wrong.put("steps",List.of(Map.of("action","wait","expected_window","Another")));
        assertThrows(IllegalArgumentException.class,()->tool.request(wrong));
        assertEquals(0,backend.prepares);
    }

    @Test public void directNavigationCanOnlyExpectAssignedWindowTitles()throws Exception {
        var request=arguments("positive");
        request.put("steps",List.of(Map.of("action","open","expected_window","Fixture",
                "navigation_link","e1cib/list/Catalog.Sample","expect",Map.of("window","Foreign"))));
        assertThrows(IllegalArgumentException.class,()->tool.request(request));
        var policy=specification.getAsJsonObject("assignment").getAsJsonObject("ui_execution");
        policy.add("windows",JsonParser.parseString("[\"Fixture\",\"Foreign\"]"));
        var assigned=new WorkerUiRunTool(new PreparedWorkerTask(specification),"direct-expect",()->fixture.project,()->service);
        assertNotNull(assigned.request(request));
        assertEquals(0,backend.prepares);
    }
    @Test public void explicitlyAssignedEmptyApplicationWindowRemainsAnExactTitle()throws Exception {
        var policy=specification.getAsJsonObject("assignment").getAsJsonObject("ui_execution");
        policy.add("windows",JsonParser.parseString("[\"\"]"));
        var empty=new WorkerUiRunTool(new PreparedWorkerTask(specification),"empty-application",()->fixture.project,()->service);
        var request=arguments("positive");
        request.put("steps",List.of(Map.of("action","wait","expected_window","","expect",Map.of("window",""))));
        assertNotNull(empty.request(request));
        request.put("steps",List.of(Map.of("action","wait","expected_window","Unassigned")));
        assertThrows(IllegalArgumentException.class,()->empty.request(request));
        policy.add("windows",JsonParser.parseString("[\"\",\"\"]"));
        assertThrows(IllegalArgumentException.class,()->new PreparedWorkerTask(specification));
    }

    @Test public void uiOnlyAssignmentsCanPinTheSourceDeliveryWithoutAYaxunitTool()throws Exception {
        specification.getAsJsonObject("assignment").add("expected_delivery",JsonParser.parseString("""
            {"target_binding":"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
             "generation_id":"native-generation","source_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"}
            """));
        assertNotNull(new PreparedWorkerTask(specification).expectedDelivery());
    }

    @Test public void eachWorkerNamespacesItsIdempotencyKeys()throws Exception {
        WorkerUiRunTool another=new WorkerUiRunTool(new PreparedWorkerTask(specification),"worker-two",()->fixture.project,()->service);
        assertEquals(tool.request(arguments("positive")),tool.request(arguments("positive")));
        assertNotEquals(tool.request(arguments("positive")).get("idempotency_key"),another.request(arguments("positive")).get("idempotency_key"));
        assertNotEquals(tool.request(arguments("positive")).get("idempotency_key"),tool.request(arguments("negative")).get("idempotency_key"));
    }

    @Test public void allAssignedCasesNeedSettledPrimaryEvidenceAndWritesInvalidateIt()throws Exception {
        assertTrue(tool.execute(arguments("positive")).get(5,TimeUnit.SECONDS).isSuccess());
        assertFalse(tool.snapshot().get("complete").getAsBoolean());
        assertTrue(tool.execute(arguments("negative")).get(5,TimeUnit.SECONDS).isSuccess());
        assertTrue(tool.snapshot().get("complete").getAsBoolean());
        assertEquals(2,tool.snapshot().getAsJsonArray("receipts").size());
        JsonObject witness=tool.snapshot().getAsJsonArray("receipts").get(0).getAsJsonObject();
        assertEquals(witness.get("receipt_sha256").getAsString(),TaskSessionService.fingerprint(service.details(witness.get("ui_run_id").getAsString())));
        Object previousKey=tool.request(arguments("positive")).get("idempotency_key");
        tool.invalidate();
        assertNotEquals(previousKey,tool.request(arguments("positive")).get("idempotency_key"));
        assertFalse(tool.snapshot().get("complete").getAsBoolean());
        assertTrue(tool.snapshot().getAsJsonArray("receipts").isEmpty());
        assertEquals(2,backend.cleans);
    }

    @Test public void cancellationWaitsForTheOriginalPreparationAndOwnedCleanup()throws Exception {
        backend.preparationGate=new CountDownLatch(1);
        CancellationSource cancellation=new CancellationSource();
        var future=tool.execute(arguments("positive"),ToolExecutionContext.unscoped(),cancellation);
        assertTrue(backend.entered.await(3,TimeUnit.SECONDS));
        try {
            cancellation.cancel();
            assertFalse(future.isDone());
            assertEquals(0,backend.cleans);
        } finally {backend.preparationGate.countDown();}
        assertFalse(future.get(5,TimeUnit.SECONDS).isSuccess());
        assertEquals(0,backend.submits);
        assertEquals(1,backend.cleans);
        assertFalse(tool.needsReview());
    }

    @Test public void unknownUiOutcomeRequiresArchitectControlAfterCleanup()throws Exception {
        backend.unknown=true;
        assertFalse(tool.execute(arguments("positive")).get(5,TimeUnit.SECONDS).isSuccess());
        assertTrue(tool.needsReview());
        assertTrue(tool.snapshot().has("unresolved"));
        assertEquals(1,backend.cleans);
        assertFalse(tool.snapshot().get("complete").getAsBoolean());
    }

    @Test public void uiPermissionsAreValidatedBeforeAnyModelRequest()throws Exception {
        var assignment=specification.getAsJsonObject("assignment");
        assignment.getAsJsonObject("ui_execution").addProperty("target","parent");
        assertThrows(IllegalArgumentException.class,()->new PreparedWorkerTask(specification));
        assignment.getAsJsonObject("ui_execution").addProperty("target","task");
        specification.addProperty("profile","explore");
        assignment.add("write_files",JsonParser.parseString("[]"));
        assertThrows(IllegalArgumentException.class,()->new PreparedWorkerTask(specification));
    }

    @Test public void publicAdmissionIncludesUiAndAcceptanceRejectsMissingUiEvidence()throws Exception {
        assertTrue(WorkerToolCatalog.supports("edt_ui_run"));
        assertTrue(WorkerTestEvidence.required(specification));
        assertThrows(java.io.IOException.class,()->WorkerTestEvidence.verify(specification,new JsonObject()));
        assertTrue(new com.codepilot1c.core.tools.AgentWorkerTool().getParameterSchema().contains("ui_execution"));
    }

    private WorkerUiRunTool testpilotTool()throws Exception {
        var policy=specification.getAsJsonObject("assignment").getAsJsonObject("ui_execution");
        policy.addProperty("driver","testpilot");
        policy.add("forms",JsonParser.parseString("[\"Document.Purchase.Form.Object\"]"));
        return new WorkerUiRunTool(new PreparedWorkerTask(specification),"testpilot-worker",()->fixture.project,()->service);
    }

    private Map<String,Object> testpilotArguments() {
        var arguments=arguments("positive");
        arguments.put("steps",List.of(Map.of("action","wait","expected_form","Document.Purchase.Form.Object",
                "expect",Map.of("form","Document.Purchase.Form.Object"))));
        return arguments;
    }

    @Test public void assignedTestpilotDriverIsHostOwnedAndWorksThroughTheNormalTool()throws Exception {
        var assigned=testpilotTool();
        var request=assigned.request(testpilotArguments());
        assertEquals("testpilot",request.get("driver"));
        assertTrue(assigned.getParameterSchema().contains("sheet_assert"));
        assertTrue(assigned.execute(testpilotArguments()).get(5,TimeUnit.SECONDS).isSuccess());
        assertEquals("testpilot",backend.driver);
        assertEquals(1,backend.submits);
        assertEquals(1,backend.cleans);
    }

    @Test public void testpilotCannotReadOrExpectAnUnassignedForm()throws Exception {
        var assigned=testpilotTool();
        for(String field:List.of("expected_form","expect")) {
            var step=new LinkedHashMap<String,Object>(Map.of("action","wait","expected_form","Document.Purchase.Form.Object",
                    "expect",Map.of("form","Document.Purchase.Form.Object")));
            if(field.equals("expect"))step.put(field,Map.of("form","Document.Foreign.Form.Object"));
            else step.put(field,"Document.Foreign.Form.Object");
            var arguments=testpilotArguments();arguments.put("steps",List.of(step));
            assertThrows(IllegalArgumentException.class,()->assigned.request(arguments));
        }
        assertEquals(0,backend.prepares);
    }

    @Test public void testpilotAssignmentRequiresItsExplicitFormsBeforeAnyModelCall()throws Exception {
        var policy=specification.getAsJsonObject("assignment").getAsJsonObject("ui_execution");
        policy.addProperty("driver","testpilot");
        assertThrows(IllegalArgumentException.class,()->new PreparedWorkerTask(specification));
        policy.add("forms",JsonParser.parseString("[]"));
        assertThrows(IllegalArgumentException.class,()->new PreparedWorkerTask(specification));
    }

    private static final class Backend implements UiRunService.Backend {
        int prepares,submits,cleans;
        String driver="direct";
        boolean unknown;
        CountDownLatch entered=new CountDownLatch(1),preparationGate=new CountDownLatch(0);
        public Map<String,Object> prepare(Map<String,Object> request,String key)throws Exception {
            prepares++;
            driver=(String)request.getOrDefault("driver","direct");
            entered.countDown();
            if(!preparationGate.await(4,TimeUnit.SECONDS))throw new IllegalStateException("Fixture gate timed out");
            return Map.of("preparation_id","prep-"+TaskSessionService.fingerprint(List.of(request.get("project"),key)),"ready",true);
        }
        public Map<String,Object> client(String preparation){return Map.of("client_id","owned-client","driver",driver);}
        public String openSession(String project,String client,String run){return "task-"+java.util.UUID.nameUUIDFromBytes((project+"\0"+run).getBytes(java.nio.charset.StandardCharsets.UTF_8));}
        public Map<String,Object> observe(String session,String client,Map<String,Object> timing){return Map.of("success",true,"snapshot_id","observed","window",Map.of("title","Fixture","form_name","Document.Purchase.Form.Object"));}
        public Map<String,Object> submit(String session,String client,Map<String,Object> request){submits++;return Map.of("operation_id","own-operation");}
        public Map<String,Object> collect(String session,String client,Map<String,Object> submitted){return Map.of("success",!unknown,"postcondition_verified",!unknown,"outcome_unknown",unknown,"results",List.of(Map.of("success",!unknown,"postcondition_verified",!unknown,"step_index",0)));}
        public List<Map<String,Object>> capture(String client){return List.of(Map.of("image_path","owned.png"));}
        public Map<String,Object> cleanupPlan(String preparation){return Map.of("plan_sha256","own-plan");}
        public Map<String,Object> cleanup(String preparation,String plan){cleans++;return Map.of("cleaned",true);}
        public boolean closeSession(String session,String client){return true;}
    }
}

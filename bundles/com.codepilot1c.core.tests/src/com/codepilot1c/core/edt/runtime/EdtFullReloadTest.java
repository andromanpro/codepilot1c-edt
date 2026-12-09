// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.edt.runtime;
import static org.junit.Assert.*;
import org.junit.Test;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.*;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com._1c.g5.v8.dt.platform.services.core.infobases.sync.IInfobaseChangesResolver;
import com._1c.g5.v8.dt.platform.services.core.infobases.sync.IInfobaseConfigurationChange;
import com._1c.g5.v8.dt.platform.services.core.infobases.sync.IInfobaseUpdateConflictResolver;
import com._1c.g5.v8.dt.platform.services.core.infobases.sync.InfobaseConflictResolution;
import com._1c.g5.v8.dt.platform.services.core.infobases.sync.InfobaseConflictResolutionResult;
import com._1c.g5.v8.dt.platform.services.core.infobases.sync.v2.IUpdateInfobaseFlow;
public class EdtFullReloadTest {
 @Rule public TemporaryFolder temporary = new TemporaryFolder();

 @Test public void packagedMainDeliveryDeclaresItsNativeApiImports() throws Exception {
  try (var bundle = new java.util.jar.JarFile(System.getProperty("core.bundle.path"))) {
   String declarations = bundle.getManifest().getMainAttributes().getValue("Import-Package");
   assertNotNull("The packaged bundle must declare native API imports", declarations);
   var packages = java.util.Arrays.stream(declarations.split(","))
           .map(value -> value.split(";", 2)[0].trim())
           .collect(java.util.stream.Collectors.toSet());
   for (String required : java.util.List.of(
           "com._1c.g5.v8.dt.core.platform",
           "com._1c.g5.v8.dt.platform.services.core.infobases.sync",
           "com._1c.g5.v8.dt.platform.services.core.infobases.sync.v2",
           "com._1c.g5.v8.dt.platform.services.core.profiles",
           "com._1c.g5.v8.dt.platform.services.core.runtimes.environments",
           "com._1c.g5.v8.dt.platform.services.model",
           "org.apache.commons.lang3.tuple")) {
    assertTrue("The packaged native main delivery cannot load " + required, packages.contains(required));
   }
  }
 }

 public static class Manager {
  int full,incremental;
  public IStatus reloadInfobase(IProject p,InfobaseReference r,Object c,boolean keep,IProgressMonitor m){full++;return Status.OK_STATUS;}
  public IStatus updateInfobase(IProject p,InfobaseReference r,Object c,boolean keep,IProgressMonitor m){incremental++;return Status.OK_STATUS;}
 }
 @Test public void explicitFullUsesNativeReloadAndNeverIncremental()throws Exception{check(true,false,1,0);}
 @Test public void pendingRestoreForcesFullEvenWhenCallerRequestsIncremental()throws Exception{check(false,true,1,0);}
 @Test public void ordinarySubsequentUpdateCanRemainIncremental()throws Exception{check(false,false,0,1);}
 @Test public void failedEqualityCheckKeepsFullRequirement()throws Exception {
  var manager=new Manager();var gateway=new EdtRuntimeGateway(){@Override public Object getInfobaseSynchronizationManager(){return manager;}};
  boolean[] marker={false};
  var service=new EdtRuntimeService(gateway){
   @Override protected boolean fullReloadRequired(InfobaseReference ref){return marker[0];}
   @Override protected void fullReloadStarted(InfobaseReference ref){marker[0]=true;}
   @Override protected void verifyFullReload(IProject p,InfobaseReference r,IProgressMonitor m){throw new IllegalStateException("not equal");}
   @Override protected void fullReloadCompleted(InfobaseReference ref){marker[0]=false;}
  };
  try{service.updateInfobase(null,null,true,new NullProgressMonitor(),true);fail();}catch(IllegalStateException expected){}
  assertTrue(marker[0]);assertEquals(1,manager.full);assertEquals(0,manager.incremental);
 }
 @Test public void hiddenVanessaFormUsesThePlatformBooleanLiteral()throws Exception {
  var method=EdtRuntimeService.class.getDeclaredMethod("buildStartupOption",java.io.File.class,java.io.File.class,boolean.class,boolean.class,boolean.class);
  method.setAccessible(true);
  String startup=(String)method.invoke(new EdtRuntimeService(),null,null,false,true,false);
  assertTrue(startup.contains(";ShowMainForm=Ложь"));
 }
 @Test public void asynchronousUpdateFailureCannotBecomeADoneResult()throws Exception {
  var resolver=new EdtProjectResolver(){@Override public InfobaseReference resolveInfobase(String n,java.io.File w){return null;}};
  var runtime=new EdtRuntimeService(){@Override public boolean requiresFullReload(String n){throw new IllegalStateException("test update failure");}};
  var tool=new com.codepilot1c.core.tools.workspace.EdtUpdateInfobaseTool(resolver,runtime);
  var method=tool.getClass().getDeclaredMethod("runUpdateAndRenderResult",String.class,String.class,boolean.class,java.io.File.class,boolean.class,com.codepilot1c.core.edt.infobase.StoredConfigurationVerification.Expectations.class);method.setAccessible(true);
  try{method.invoke(tool,"test-op","test-project",true,null,false,null);fail();}
  catch(java.lang.reflect.InvocationTargetException expected){assertTrue(expected.getCause() instanceof IllegalStateException);assertTrue(expected.getCause().getMessage().contains("test update failure"));}
 }
 @Test public void canonicalBoundUpdateReadsTheActualFlagsAndUsesCapturedNativeReferences() throws Exception {
  GuardedFixture fixture = new GuardedFixture(temporary.newFolder().toPath().toRealPath());
  var result = fixture.dispatcher().execute(fixture.parameters(), fixture.context(),
          com.codepilot1c.runtime.agent.CancellationToken.none()).get();
  assertTrue(result.getContent(), result.isSuccess());
  var json = com.google.gson.JsonParser.parseString(result.getContent()).getAsJsonObject();
  assertEquals(EdtRuntimeService.MAIN_CONFIGURATION_ENGINE, json.get("engine").getAsString());
  assertEquals("incremental", json.get("update_mode").getAsString());
  assertEquals("main_configuration", json.get("delivery_scope").getAsString());
  assertEquals("approved-generation", json.get("generation_before").getAsString());
  assertEquals(fixture.binding(), json.get("target_binding").getAsString());
  assertSame(fixture.project, fixture.manager.project);
  assertSame(fixture.base, fixture.manager.base);
  assertEquals(0, fixture.manager.full);
  assertEquals(1, fixture.manager.incremental);
  assertEquals("approved-generation", fixture.checkpoint);
  assertFalse(result.getContent().contains("fixture-secret"));
  assertFalse(result.getContent().contains("infobase_connection"));
 }

 @Test public void boundUpdateRejectsChangedBaseOrPhysicalProjectBeforeNativeMutation() throws Exception {
  for (boolean changeProject : java.util.List.of(false, true)) {
   GuardedFixture fixture = new GuardedFixture(temporary.newFolder().toPath().toRealPath());
   var target = fixture.runtime.prepareConfigurationUpdate("Main", fixture.base, fixture.binding());
   if (changeProject) fixture.currentProject = EdtExtensionUpdateServiceTest.project("Other", true);
   else fixture.currentBase = EdtExtensionUpdateServiceTest.infobase("File=other;");
   assertThrows(EdtToolException.class, () -> fixture.runtime.updateConfiguration(target, "approved-generation", new NullProgressMonitor()));
   assertEquals(0, fixture.manager.full);
  }
 }

 @Test public void guardedConfigurationCallbackCannotReachTheOverrideResolver() throws Exception {
  var resolver = new EdtExtensionUpdateServiceTest.ConflictResolver();
  var method = EdtExtensionUpdateServiceTest.Callback.class.getMethod("resolveInfobaseChanges", Object.class);
  assertThrows(EdtToolException.class, () -> EdtRuntimeService.handleConfigurationUpdateCallback(
          new Object(), method, new Object[] {resolver}, false));
  assertEquals(0, resolver.calls);
 }

 @Test public void legacyConfigurationCallbackKeepsItsExistingOverridePolicy() throws Exception {
  var resolver = new EdtExtensionUpdateServiceTest.ConflictResolver();
  var method = EdtExtensionUpdateServiceTest.Callback.class.getMethod("resolveInfobaseChanges", Object.class);
  assertEquals(EdtExtensionUpdateServiceTest.ConflictResult.OVERRIDDEN,
          EdtRuntimeService.handleConfigurationUpdateCallback(new Object(), method, new Object[] {resolver}, true));
  assertEquals(1, resolver.calls);
 }

 public static class NativeConflictResolver {
  int calls;
  Object result = com._1c.g5.v8.dt.platform.services.core.infobases.sync.InfobaseConflictResolutionResult.OVERRIDDEN;
  public Object overrideConflict() { calls++; return result; }
 }

 private java.lang.reflect.Method nativeConflictCallback() {
  return java.util.Arrays.stream(com._1c.g5.v8.dt.platform.services.core.infobases.sync.IInfobaseChangesResolver.class.getMethods())
          .filter(method -> method.getName().equals("resolveInfobaseChanges")).findFirst().orElseThrow();
 }

 @Test public void nativeConfigurationConflictReturnsTheActualSdkWrapper() throws Exception {
  var resolver = new NativeConflictResolver();
  Object result = EdtRuntimeService.handleConfigurationUpdateCallback(new Object(), nativeConflictCallback(),
          new Object[] {resolver}, true);
  assertTrue("The real EDT callback requires InfobaseConflictResolution", result instanceof
          com._1c.g5.v8.dt.platform.services.core.infobases.sync.InfobaseConflictResolution);
  var resolution = (com._1c.g5.v8.dt.platform.services.core.infobases.sync.InfobaseConflictResolution) result;
  assertEquals(resolver.result, resolution.getResolutionResult());
  assertEquals(1, resolver.calls);
 }

 @Test public void nativeExtensionConflictReturnsTheActualSdkWrapper() throws Exception {
  var resolver = new NativeConflictResolver();
  Object result = EdtRuntimeService.handleExtensionUpdateCallback(new Object(), nativeConflictCallback(),
          new Object[] {resolver}, true);
  assertTrue(result instanceof com._1c.g5.v8.dt.platform.services.core.infobases.sync.InfobaseConflictResolution);
  assertEquals(1, resolver.calls);
 }

 @Test public void nativeConflictWrapperAndItsFutureArePreserved() throws Exception {
  var resolver = new NativeConflictResolver();
  var future = new java.util.concurrent.CompletableFuture<IStatus>();
  resolver.result = new com._1c.g5.v8.dt.platform.services.core.infobases.sync.InfobaseConflictResolution(future);
  Object result = EdtRuntimeService.handleConfigurationUpdateCallback(new Object(), nativeConflictCallback(),
          new Object[] {resolver}, true);
  assertSame(resolver.result, result);
  assertSame(future, ((com._1c.g5.v8.dt.platform.services.core.infobases.sync.InfobaseConflictResolution) result).getConflictResolution());
 }

 @Test public void missingConfigurationOverrideCannotReportSuccess() throws Exception {
  var resolver = new NativeConflictResolver();
  resolver.result = null;
  var legacy = EdtExtensionUpdateServiceTest.Callback.class.getMethod("resolveInfobaseChanges", Object.class);
  assertThrows(EdtToolException.class, () -> EdtRuntimeService.handleConfigurationUpdateCallback(
          new Object(), legacy, new Object[] {resolver}, true));
  assertEquals(1, resolver.calls);
 }

 @Test public void nativeGuardedCallbackStillRefusesConflictWithoutInvokingResolver() {
  var resolver = new NativeConflictResolver();
  assertThrows(EdtToolException.class, () -> EdtRuntimeService.handleConfigurationUpdateCallback(
          new Object(), nativeConflictCallback(), new Object[] {resolver}, false));
  assertEquals(0, resolver.calls);
 }

 private static <T> T nativeMarker(Class<T> contract) {
  return contract.cast(java.lang.reflect.Proxy.newProxyInstance(contract.getClassLoader(),
          new Class<?>[] {contract}, (proxy, method, arguments) -> null));
 }

 @Test public void actualSdkCallbackMapsAllNineResolverArgumentsThroughATypedProxy() throws Exception {
  var project = EdtExtensionUpdateServiceTest.project("Main", true);
  var base = EdtExtensionUpdateServiceTest.infobase("File=private-fixture;");
  var added = new java.util.LinkedHashSet<org.eclipse.emf.ecore.EObject>();
  var changed = new java.util.LinkedHashSet<org.eclipse.emf.ecore.EObject>();
  var removed = new java.util.LinkedHashSet<String>();
  var change = nativeMarker(IInfobaseConfigurationChange.class);
  var assist = nativeMarker(IInfobaseUpdateConflictResolver.IConflictResolveAssist.class);
  var flow = nativeMarker(IUpdateInfobaseFlow.class);
  var monitor = new NullProgressMonitor();
  Object[] expected = {project, base, added, changed, removed, change, assist, flow, monitor};
  var calls = new java.util.concurrent.atomic.AtomicInteger();
  var resolver = (IInfobaseUpdateConflictResolver) java.lang.reflect.Proxy.newProxyInstance(
          IInfobaseUpdateConflictResolver.class.getClassLoader(), new Class<?>[] {IInfobaseUpdateConflictResolver.class},
          (proxy, method, arguments) -> {
           assertEquals("overrideConflict", method.getName());
           assertArrayEquals(expected, arguments);
           for (int index = 0; index < expected.length; index++) assertSame(expected[index], arguments[index]);
           calls.incrementAndGet();
           return InfobaseConflictResolutionResult.OVERRIDDEN;
          });
  Object[] arguments = {project, base, added, changed, removed, change, resolver, assist, flow, monitor};
  for (boolean extension : java.util.List.of(false, true)) {
   var callback = java.lang.reflect.Proxy.newProxyInstance(IInfobaseChangesResolver.class.getClassLoader(),
           new Class<?>[] {IInfobaseChangesResolver.class}, (proxy, method, values) -> extension
                   ? EdtRuntimeService.handleExtensionUpdateCallback(proxy, method, values, true)
                   : EdtRuntimeService.handleConfigurationUpdateCallback(proxy, method, values, true));
   var resolution = (InfobaseConflictResolution) nativeConflictCallback().invoke(callback, arguments);
   assertEquals(InfobaseConflictResolutionResult.OVERRIDDEN, resolution.getResolutionResult());
  }
  assertEquals(2, calls.get());
 }

 @Test public void boundUpdateRejectsRelaxedFlagsAndOtherRuntimeOwner() throws Exception {
  for (String field : java.util.List.of("full_reload", "allow_conflict_override", "async", "dry_run")) {
   GuardedFixture fixture = new GuardedFixture(temporary.newFolder().toPath().toRealPath());
   var parameters = fixture.parameters();
   parameters.put(field, true);
   assertFalse(fixture.dispatcher().execute(parameters).get().isSuccess());
   assertEquals(0, fixture.manager.full);
  }
  GuardedFixture fixture = new GuardedFixture(temporary.newFolder().toPath().toRealPath());
  fixture.owner = "Parent";
  assertFalse(fixture.dispatcher().execute(fixture.parameters()).get().isSuccess());
  assertEquals(0, fixture.manager.full);
  for (Object checkpoint : java.util.List.of("", " ", 1)) {
   var parameters = fixture.parameters();
   parameters.put("expected_generation_id", checkpoint);
   assertFalse(fixture.dispatcher().execute(parameters).get().isSuccess());
  }
 }

 @Test public void canonicalDispatcherPreservesTheAssignedContextAndCancellation() throws Exception {
  GuardedFixture fixture = new GuardedFixture(temporary.newFolder().toPath().toRealPath());
  var cancellation = new com.codepilot1c.runtime.agent.CancellationSource();
  cancellation.cancel();
  assertFalse(fixture.dispatcher().execute(fixture.parameters(), fixture.context(), cancellation).get().isSuccess());
  assertEquals(0, fixture.manager.full);
  var wrongContext = new com.codepilot1c.core.tools.ToolExecutionContext("code",
          com.codepilot1c.core.agent.profiles.AgentCapability.MUTATING, 0,
          temporary.newFolder().toPath().toRealPath().toString(), "job");
  assertFalse(fixture.dispatcher().execute(fixture.parameters(), wrongContext,
          com.codepilot1c.runtime.agent.CancellationToken.none()).get().isSuccess());
  assertEquals(0, fixture.manager.full);
 }

 public static class GuardedManager {
  int full, incremental;
  IProject project;
  InfobaseReference base;
  public IStatus reloadInfobase(IProject project, InfobaseReference base, Object callback, boolean keep,
          IProgressMonitor monitor) throws Exception {
   full++;
   throw new AssertionError("The guarded main route must never call public reloadInfobase");
  }
  public IStatus updateInfobase(IProject project, InfobaseReference base, Object callback, boolean keep,
          IProgressMonitor monitor) {
   throw new AssertionError("The guarded main route must never call public updateInfobase");
  }
 }

 private final class GuardedFixture {
  final java.nio.file.Path root;
  final IProject project;
  IProject currentProject;
  final InfobaseReference base = guardedBase("File=private-base;Pwd=fixture-secret;");
  InfobaseReference currentBase = base;
  final GuardedManager manager = new GuardedManager();
  final EdtRuntimeService runtime;
  final com.codepilot1c.core.tools.workspace.EdtUpdateInfobaseTool tool;
  String owner = "Main";
  String checkpoint;

  GuardedFixture(java.nio.file.Path root) {
   this.root = root;
   project = EdtExtensionUpdateServiceTest.proxy(IProject.class, java.util.Map.of("getName", "Main", "exists", true,
           "isOpen", true, "getLocation", org.eclipse.core.runtime.Path.fromOSString(root.toString())));
   currentProject = project;
   runtime = new EdtRuntimeService(new EdtRuntimeGateway() {
    @Override public IProject resolveProject(String name) { return currentProject; }
    @Override public Object getInfobaseSynchronizationManager() { return manager; }
   }) {
    @Override public InfobaseReference resolveDefaultInfobase(String name) { return currentBase; }
    @Override protected boolean fullReloadRequired(InfobaseReference ref) { return false; }
    @Override protected void fullReloadStarted(InfobaseReference ref) { }
    @Override protected void fullReloadCompleted(InfobaseReference ref) { }
    @Override protected void verifyFullReload(IProject p, InfobaseReference ref, IProgressMonitor monitor) { }
    @Override public boolean updateConfiguration(ConfigurationUpdateTarget target, String expectedGeneration,
            IProgressMonitor monitor) throws Exception {
     verifyConfigurationTarget(target);
     checkpoint = expectedGeneration;
     manager.project = target.project();
     manager.base = target.infobase();
     manager.incremental++;
     return true;
    }
   };
   tool = new com.codepilot1c.core.tools.workspace.EdtUpdateInfobaseTool(new EdtProjectResolver() {
    @Override public InfobaseReference resolveInfobase(String name, java.io.File workspace) { return currentBase; }
    @Override public String resolveTestRuntimeProjectName(String name, java.io.File workspace) { return owner; }
   }, runtime) {
    @Override protected java.io.File getWorkspaceRoot() { return root.toFile(); }
   };
  }

  String binding() { return EdtExtensionUpdateService.binding(base); }

  java.util.Map<String, Object> parameters() {
   return new java.util.HashMap<>(java.util.Map.of("command", "update_infobase", "project_name", "Main",
           "expected_target_binding", binding(), "expected_generation_id", "approved-generation", "full_reload", false, "async", false,
           "dry_run", false, "keep_connected", true, "allow_conflict_override", false));
  }

  com.codepilot1c.core.tools.ToolExecutionContext context() {
   return new com.codepilot1c.core.tools.ToolExecutionContext("code",
           com.codepilot1c.core.agent.profiles.AgentCapability.MUTATING, 0, root.toString(), "job");
  }

  com.codepilot1c.core.tools.ITool dispatcher() throws Exception {
   var constructor = com.codepilot1c.core.tools.diagnostics.EdtDiagnosticsTool.class.getDeclaredConstructor(
           com.codepilot1c.core.tools.ITool.class, com.codepilot1c.core.tools.ITool.class,
           com.codepilot1c.core.tools.ITool.class, com.codepilot1c.core.tools.ITool.class, com.codepilot1c.core.tools.ITool.class);
   constructor.setAccessible(true);
   return constructor.newInstance(tool, tool, tool, tool, tool);
  }
 }

 @Test public void nativeFlowGuardRejectsFullAtTheActualReaderAfterPreflight() throws Exception {
  FlowProbe probe = new FlowProbe(temporary.newFile().toPath());
  assertThrows(EdtToolException.class, () -> EdtMainConfigurationUpdate.executeFlow(probe.flow, () -> { }, guarded -> {
   probe.full = true;
   guarded.isFullReloadRequired();
   probe.imports++;
   return new com._1c.g5.v8.dt.platform.services.core.infobases.sync.InfobaseSyncResolution(true);
  }));
  assertEquals(0, probe.imports);
  assertEquals(1, probe.cancels);
 }

 @Test public void guardedLifecycleFullRequirementCannotPromoteToAnyNativeManagerRoute() throws Exception {
  GuardedFixture fixture = new GuardedFixture(temporary.newFolder().toPath().toRealPath());
  int[] nativeCalls = {0};
  var runtime = new EdtRuntimeService(new EdtRuntimeGateway() {
   @Override public IProject resolveProject(String name) { return fixture.project; }
   @Override public Object getInfobaseSynchronizationManager() { nativeCalls[0]++; throw new AssertionError("manager fallback"); }
   @Override public SynchronizationLease acquireNativeInfobaseSynchronizationManager() { nativeCalls[0]++; throw new AssertionError("native dispatch"); }
  }) {
   @Override public InfobaseReference resolveDefaultInfobase(String name) { return fixture.base; }
   @Override protected boolean fullReloadRequired(InfobaseReference base) { return true; }
  };
  var target = runtime.prepareConfigurationUpdate("Main", fixture.base, fixture.binding());
  EdtToolException failure = assertThrows(EdtToolException.class,
          () -> runtime.updateConfiguration(target, "approved-generation", new NullProgressMonitor()));
  assertEquals(EdtToolErrorCode.EDT_NOT_READY, failure.getCode());
  assertEquals(0, nativeCalls[0]);
 }

 @Test public void cancelledFlowGuardCancelsTheRealHandleBeforeImport() throws Exception {
  FlowProbe probe = new FlowProbe(temporary.newFile().toPath());
  assertThrows(OperationCanceledException.class, () -> EdtMainConfigurationUpdate.executeFlow(probe.flow,
          () -> { throw new OperationCanceledException(); }, guarded -> {
           probe.imports++;
           return new com._1c.g5.v8.dt.platform.services.core.infobases.sync.InfobaseSyncResolution(true);
          }));
  assertEquals(0, probe.imports);
  assertEquals(1, probe.cancels);
 }

 @Test public void nativeFlowGuardRejectsFullSetterBeforeChangingTheRealFlow() throws Exception {
  FlowProbe probe = new FlowProbe(temporary.newFile().toPath());
  var guarded = EdtMainConfigurationUpdate.guardFlow(probe.flow, () -> { });
  assertThrows(EdtToolException.class, () -> guarded.setFullReloadRequired(null));
  assertFalse(probe.full);
 }

 @Test public void nativeFlowGuardRechecksDumpInformationAfterNativeOptionsWereCreated() throws Exception {
  FlowProbe probe = new FlowProbe(temporary.newFile().toPath());
  assertThrows(EdtToolException.class, () -> EdtMainConfigurationUpdate.executeFlow(probe.flow, () -> { }, guarded -> {
   assertEquals(probe.dump, guarded.getCurrentConfigDumpInfoPath());
   java.nio.file.Files.delete(probe.dump);
   guarded.getCurrentConfigDumpInfoPath();
   probe.imports++;
   return new com._1c.g5.v8.dt.platform.services.core.infobases.sync.InfobaseSyncResolution(true);
  }));
  assertEquals(0, probe.imports);
  assertEquals(1, probe.cancels);
 }

 @Test public void emptyOrRemovedOnlyDeltaCannotEnterTheReverseProjectFlow() throws Exception {
  FlowProbe probe = new FlowProbe(temporary.newFile().toPath());
  probe.delta = org.apache.commons.lang3.tuple.Triple.of(java.util.Set.of(), java.util.Set.of(), java.util.Set.of("removed"));
  int[] reverse = {0};
  assertThrows(EdtToolException.class, () -> EdtMainConfigurationUpdate.executeFlow(probe.flow, () -> { }, guarded -> {
   guarded.collectEdtObjectChanges();
   reverse[0]++;
   return new com._1c.g5.v8.dt.platform.services.core.infobases.sync.InfobaseSyncResolution(true);
  }));
  assertEquals(0, reverse[0]);
  assertEquals(1, probe.cancels);
 }

 @Test public void unknownOrForeignDatabaseGenerationRejectsBeforeTheImportBody() throws Exception {
  for (String generation : new String[] {null, "", "foreign-generation"}) {
   FlowProbe probe = new FlowProbe(temporary.newFile().toPath());
   assertThrows(EdtToolException.class, () -> EdtMainConfigurationUpdate.executeFlow(probe.flow,
           () -> EdtMainConfigurationUpdate.requireGeneration("approved-generation", generation), guarded -> {
            probe.imports++;
            return new com._1c.g5.v8.dt.platform.services.core.infobases.sync.InfobaseSyncResolution(true);
           }));
   assertEquals(0, probe.imports);
   assertEquals(1, probe.cancels);
  }
 }

 @Test public void sameUuidWithAStaleActualConnectionCannotReplaceTheApprovedBase() throws Exception {
  GuardedFixture fixture = new GuardedFixture(temporary.newFolder().toPath().toRealPath());
  var target = fixture.runtime.prepareConfigurationUpdate("Main", fixture.base, fixture.binding());
  InfobaseReference foreign = guardedBase("File=foreign;");
  assertEquals(fixture.base.getUuid(), foreign.getUuid());
  assertThrows(EdtToolException.class, () -> EdtMainConfigurationUpdate.requireConnectionIdentity(
          target, fixture.project, foreign));
 }

 @Test public void nativeBodyFailureIsUnwrappedAndHasNoManagerRetry() throws Exception {
  FlowProbe probe = new FlowProbe(temporary.newFile().toPath());
  IllegalStateException failure = new IllegalStateException("support-settings failure");
  int[] dispatches = {0};
  assertSame(failure, assertThrows(IllegalStateException.class, () -> EdtMainConfigurationUpdate.executeFlow(
          probe.flow, () -> { }, guarded -> {
           dispatches[0]++;
           throw failure;
          })));
  assertEquals(1, dispatches[0]);
  assertEquals(1, probe.cancels);
  FlowProbe delegate = new FlowProbe(temporary.newFile().toPath());
  delegate.collectionFailure = failure;
  assertSame(failure, assertThrows(IllegalStateException.class,
          () -> EdtMainConfigurationUpdate.guardFlow(delegate.flow, () -> { }).collectEdtObjectChanges()));
 }

 @Test public void successfulNativeBodyFinishesTheSameFlowAndRejectsUnknownResolution() throws Exception {
  FlowProbe probe = new FlowProbe(temporary.newFile().toPath());
  EdtMainConfigurationUpdate.executeFlow(probe.flow, () -> { }, guarded -> {
   assertNotSame(probe.flow, guarded);
   guarded.collectEdtObjectChanges();
   probe.imports++;
   return new com._1c.g5.v8.dt.platform.services.core.infobases.sync.InfobaseSyncResolution(true);
  });
  assertEquals(1, probe.imports);
  assertEquals(1, probe.finishes);
  assertEquals(0, probe.cancels);
  assertFalse(EdtMainConfigurationUpdate.successful(
          com._1c.g5.v8.dt.platform.services.core.infobases.sync.InfobaseSyncResolution.UNKNOWN));
 }

 private static InfobaseReference guardedBase(String connection) {
  return EdtExtensionUpdateServiceTest.proxy(InfobaseReference.class, java.util.Map.of("getUuid", java.util.UUID.fromString("00000000-0000-0000-0000-000000000001"),
          "getConnectionString", EdtExtensionUpdateServiceTest.proxy(
                  com._1c.g5.v8.dt.platform.services.model.IConnectionString.class, java.util.Map.of("asConnectionString", connection))));
 }

 @Test public void rawAndOneReconnectableCarrierResolveWithoutConnectingOrImporting() throws Exception {
  var field = EdtMainConfigurationUpdate.pinnedField(Wrapper.class, "delegate", Object.class,
          java.lang.reflect.Modifier.PRIVATE | java.lang.reflect.Modifier.FINAL);
  for (Object raw : new Object[] {new RawConnection(), new DesignerConnection()}) {
   assertSame(raw, EdtMainConfigurationUpdate.unwrapConnection(raw, Wrapper.class, field,
           RawConnection.class, DesignerConnection.class));
   Wrapper carrier = new Wrapper(raw);
   assertSame(raw, EdtMainConfigurationUpdate.unwrapConnection(carrier, Wrapper.class, field,
           RawConnection.class, DesignerConnection.class));
   assertEquals(0, carrier.lifecycleCalls);
  }
 }

 @Test public void unknownNestedCyclicOrSubclassedCarriersCannotWidenTheConnectionSet() throws Exception {
  var field = EdtMainConfigurationUpdate.pinnedField(Wrapper.class, "delegate", Object.class,
          java.lang.reflect.Modifier.PRIVATE | java.lang.reflect.Modifier.FINAL);
  Object raw = new RawConnection();
  for (Object carrier : new Object[] {null, new Object(), new OtherRawConnection(), new Wrapper(null),
          new Wrapper(new Object()), new Wrapper(new Wrapper(raw)), new Wrapper(), new OtherWrapper(raw)}) {
   assertThrows(EdtToolException.class, () -> EdtMainConfigurationUpdate.unwrapConnection(carrier,
           Wrapper.class, field, RawConnection.class, DesignerConnection.class));
  }
 }

 @Test public void pinnedDelegateRejectsWrongDescriptorAndMutableLayout() throws Exception {
  assertThrows(EdtToolException.class, () -> EdtMainConfigurationUpdate.pinnedField(Wrapper.class,
          "delegate", String.class, java.lang.reflect.Modifier.PRIVATE | java.lang.reflect.Modifier.FINAL));
  assertThrows(EdtToolException.class, () -> EdtMainConfigurationUpdate.pinnedField(Wrapper.class,
          "delegate", Object.class, java.lang.reflect.Modifier.PRIVATE));
  assertThrows(EdtToolException.class, () -> EdtMainConfigurationUpdate.pinnedField(MutableWrapper.class,
          "delegate", Object.class, java.lang.reflect.Modifier.PRIVATE | java.lang.reflect.Modifier.FINAL));
 }

 @Test public void capturedCarrierDelegateAndAllReconnectReferencesMustRemainIdentical() throws Exception {
  GuardedFixture fixture = new GuardedFixture(temporary.newFolder().toPath().toRealPath());
  Object raw = new RawConnection(), carrier = new Wrapper(raw), settings = new Object(), installation = new Object();
  var captured = new EdtMainConfigurationUpdate.ConnectionIdentity(carrier, raw, fixture.project, fixture.base,
          settings, installation);
  EdtMainConfigurationUpdate.requireSameConnection(captured, captured);
  for (var changed : java.util.List.of(
          new EdtMainConfigurationUpdate.ConnectionIdentity(new Wrapper(raw), raw, fixture.project, fixture.base, settings, installation),
          new EdtMainConfigurationUpdate.ConnectionIdentity(carrier, new RawConnection(), fixture.project, fixture.base, settings, installation),
          new EdtMainConfigurationUpdate.ConnectionIdentity(carrier, raw, null, fixture.base, settings, installation),
          new EdtMainConfigurationUpdate.ConnectionIdentity(carrier, raw, fixture.project, null, settings, installation),
          new EdtMainConfigurationUpdate.ConnectionIdentity(carrier, raw, fixture.project, fixture.base, new Object(), installation),
          new EdtMainConfigurationUpdate.ConnectionIdentity(carrier, raw, fixture.project, fixture.base, settings, new Object()))) {
   assertThrows(EdtToolException.class, () -> EdtMainConfigurationUpdate.requireSameConnection(captured, changed));
  }
 }

 @Test public void reconnectTargetRequiresApprovedBindingAndTheActualInstallation() throws Exception {
  GuardedFixture fixture = new GuardedFixture(temporary.newFolder().toPath().toRealPath());
  var target = fixture.runtime.prepareConfigurationUpdate("Main", fixture.base, fixture.binding());
  Object raw = new RawConnection(), carrier = new Wrapper(raw), installation = new Object();
  InfobaseReference sameTarget = guardedBase("File=private-base;Pwd=fixture-secret;");
  assertNotSame(fixture.base, sameTarget);
  var accepted = new EdtMainConfigurationUpdate.ConnectionIdentity(carrier, raw, fixture.project,
          sameTarget, null, installation);
  EdtMainConfigurationUpdate.requireReconnectTarget(accepted, target, installation);
  assertThrows(EdtToolException.class, () -> EdtMainConfigurationUpdate.requireReconnectTarget(
          accepted, target, new Object()));
  for (var changed : java.util.List.of(
          new EdtMainConfigurationUpdate.ConnectionIdentity(carrier, raw, fixture.project,
                  guardedBase("File=foreign;"), null, installation),
          new EdtMainConfigurationUpdate.ConnectionIdentity(carrier, raw,
                  EdtExtensionUpdateServiceTest.project("Other", true), fixture.base, null, installation),
          new EdtMainConfigurationUpdate.ConnectionIdentity(carrier, raw, fixture.project,
                  fixture.base, null, null))) {
   assertThrows(EdtToolException.class,
           () -> EdtMainConfigurationUpdate.requireReconnectTarget(changed, target, installation));
  }
 }

 @Test public void delegateReplacementIsRecheckedAtTheExistingPreImportBoundary() throws Exception {
  FlowProbe probe = new FlowProbe(temporary.newFile().toPath());
  Object raw = new RawConnection(), carrier = new Wrapper(raw);
  var captured = new EdtMainConfigurationUpdate.ConnectionIdentity(carrier, raw, null, null, null, null);
  EdtMainConfigurationUpdate.ConnectionIdentity[] current = {captured};
  assertThrows(EdtToolException.class, () -> EdtMainConfigurationUpdate.executeFlow(probe.flow,
          () -> EdtMainConfigurationUpdate.requireSameConnection(captured, current[0]), guarded -> {
           current[0] = new EdtMainConfigurationUpdate.ConnectionIdentity(carrier, new RawConnection(), null, null, null, null);
           guarded.collectEdtObjectChanges();
           probe.imports++;
           return new com._1c.g5.v8.dt.platform.services.core.infobases.sync.InfobaseSyncResolution(true);
          }));
  assertEquals(0, probe.imports);
  assertEquals(1, probe.cancels);
 }

 @Test public void exactTwoWrapperPathPreservesTheNativeParticipantCarrier() throws Exception {
  var outer = EdtMainConfigurationUpdate.pinnedField(Wrapper.class, "delegate", Object.class,
          java.lang.reflect.Modifier.PRIVATE | java.lang.reflect.Modifier.FINAL);
  var inner = EdtMainConfigurationUpdate.pinnedField(ParticipantWrapper.class, "delegate", Object.class,
          java.lang.reflect.Modifier.PRIVATE | java.lang.reflect.Modifier.FINAL);
  for (Object raw : new Object[] {new RawConnection(), new DesignerConnection()}) {
   for (Object carrier : new Object[] {raw, new Wrapper(raw), new Wrapper(new ParticipantWrapper(raw))}) {
    var path = EdtMainConfigurationUpdate.connectionPath(carrier, Wrapper.class, outer,
            ParticipantWrapper.class, inner, RawConnection.class, DesignerConnection.class);
    assertSame(raw, path.raw());
    if (carrier instanceof Wrapper wrapper && wrapper.delegate instanceof ParticipantWrapper participant) {
     assertSame(participant, path.participantCarrier());
    } else assertNull(path.participantCarrier());
   }
  }
 }

 @Test public void twoWrapperPathRejectsWrongOrderExtraLayersAndCycles() throws Exception {
  var outer = EdtMainConfigurationUpdate.pinnedField(Wrapper.class, "delegate", Object.class,
          java.lang.reflect.Modifier.PRIVATE | java.lang.reflect.Modifier.FINAL);
  var inner = EdtMainConfigurationUpdate.pinnedField(ParticipantWrapper.class, "delegate", Object.class,
          java.lang.reflect.Modifier.PRIVATE | java.lang.reflect.Modifier.FINAL);
  Object raw = new RawConnection();
  for (Object carrier : new Object[] {new ParticipantWrapper(raw), new ParticipantWrapper(new Wrapper(raw)),
          new Wrapper(new ParticipantWrapper(new Wrapper(raw))), new Wrapper(new Wrapper(new ParticipantWrapper(raw))),
          new Wrapper(new ParticipantWrapper(new ParticipantWrapper(raw))), new Wrapper(new ParticipantWrapper())}) {
   assertThrows(EdtToolException.class, () -> EdtMainConfigurationUpdate.connectionPath(carrier,
           Wrapper.class, outer, ParticipantWrapper.class, inner, RawConnection.class, DesignerConnection.class));
  }
 }

 @Test public void participantPolicyAcceptsOnlyEmptyOrTheObservedExactPair() {
  Object mobile = new MobileParticipant(), external = new ExternalParticipant();
  EdtMainConfigurationUpdate.requireParticipantTypes(java.util.List.of(), MobileParticipant.class, ExternalParticipant.class);
  EdtMainConfigurationUpdate.requireParticipantTypes(java.util.List.of(mobile, external), MobileParticipant.class, ExternalParticipant.class);
  for (java.util.List<?> members : java.util.List.of(java.util.List.of(new Object()), java.util.List.of(mobile),
          java.util.List.of(external, mobile), java.util.List.of(mobile, mobile), java.util.List.of(mobile, new Object()))) {
   assertThrows(EdtToolException.class,
           () -> EdtMainConfigurationUpdate.requireParticipantTypes(members, MobileParticipant.class, ExternalParticipant.class));
  }
 }

 @Test public void participantCollectionOrderInstancesAndConsumedServicesRemainPinned() throws Exception {
  ParticipantFixture fixture = new ParticipantFixture();
  var captured = fixture.snapshot();
  EdtMainConfigurationUpdate.requireSameParticipants(captured, fixture.snapshot());
  for (var changed : java.util.List.of(
          new EdtMainConfigurationUpdate.ParticipantIdentity(new Object(), fixture.members, fixture.members, fixture.provider, fixture.manager),
          new EdtMainConfigurationUpdate.ParticipantIdentity(fixture.carrier, new java.util.ArrayList<>(fixture.members), fixture.members, fixture.provider, fixture.manager),
          new EdtMainConfigurationUpdate.ParticipantIdentity(fixture.carrier, fixture.members, java.util.List.of(fixture.external, fixture.mobile), fixture.provider, fixture.manager),
          new EdtMainConfigurationUpdate.ParticipantIdentity(fixture.carrier, fixture.members, java.util.List.of(new MobileParticipant(), fixture.external), fixture.provider, fixture.manager),
          new EdtMainConfigurationUpdate.ParticipantIdentity(fixture.carrier, fixture.members, fixture.members, new Object(), fixture.manager),
          new EdtMainConfigurationUpdate.ParticipantIdentity(fixture.carrier, fixture.members, fixture.members, fixture.provider, new Object()))) {
   assertThrows(EdtToolException.class, () -> EdtMainConfigurationUpdate.requireSameParticipants(captured, changed));
  }
  fixture.members.clear();
  assertThrows(EdtToolException.class, () -> EdtMainConfigurationUpdate.requireSameParticipants(captured, fixture.snapshot()));
 }

 @Test public void safeParticipantsAllowAbsentOrDisabledMobileProfileAndUnrelatedExternalProjects() throws Exception {
  GuardedFixture target = new GuardedFixture(temporary.newFolder().toPath().toRealPath());
  var approved = target.runtime.prepareConfigurationUpdate("Main", target.base, target.binding());
  ParticipantFixture fixture = new ParticipantFixture();
  fixture.projects.add(EdtExtensionUpdateServiceTest.proxy(com._1c.g5.v8.dt.core.platform.IExternalObjectProject.class,
          java.util.Map.of("getParentProject", EdtExtensionUpdateServiceTest.project("Unrelated", true),
                  "getProject", EdtExtensionUpdateServiceTest.project("External", true))));
  EdtMainConfigurationUpdate.requireParticipantsInactive(fixture.snapshot(), approved);
  fixture.enabled = Boolean.FALSE;
  EdtMainConfigurationUpdate.requireParticipantsInactive(fixture.snapshot(), approved);
  fixture.profileAbsent = true;
  fixture.enabled = Boolean.TRUE;
  EdtMainConfigurationUpdate.requireParticipantsInactive(fixture.snapshot(), approved);
  var empty = new EdtMainConfigurationUpdate.ParticipantIdentity(new Object(), java.util.List.of(), java.util.List.of(), null, null);
  EdtMainConfigurationUpdate.requireParticipantsInactive(empty, approved);
 }

 @Test public void mobilePublicationOrUnknownNativeParticipantStateRefuses() throws Exception {
  GuardedFixture target = new GuardedFixture(temporary.newFolder().toPath().toRealPath());
  var approved = target.runtime.prepareConfigurationUpdate("Main", target.base, target.binding());
  for (Object enabled : new Object[] {Boolean.TRUE, "false", new Object()}) {
   assertThrows(EdtToolException.class, () -> EdtMainConfigurationUpdate.requireMobileUpdateInactive(enabled));
  }
  ParticipantFixture fixture = new ParticipantFixture();
  fixture.enabled = Boolean.TRUE;
  assertThrows(EdtToolException.class, () -> EdtMainConfigurationUpdate.requireParticipantsInactive(fixture.snapshot(), approved));
  fixture.enabled = null;
  fixture.profileFailure = true;
  assertThrows(IllegalStateException.class, () -> EdtMainConfigurationUpdate.requireParticipantsInactive(fixture.snapshot(), approved));
  fixture.profileFailure = false;
  fixture.inventoryUnknown = true;
  assertThrows(EdtToolException.class, () -> EdtMainConfigurationUpdate.requireParticipantsInactive(fixture.snapshot(), approved));
  fixture.inventoryUnknown = false;
  fixture.inventoryFailure = true;
  assertThrows(IllegalStateException.class, () -> EdtMainConfigurationUpdate.requireParticipantsInactive(fixture.snapshot(), approved));
 }

 @Test public void dependentExternalObjectProjectRefusesEvenOutsideTheMainDelta() throws Exception {
  GuardedFixture target = new GuardedFixture(temporary.newFolder().toPath().toRealPath());
  var approved = target.runtime.prepareConfigurationUpdate("Main", target.base, target.binding());
  ParticipantFixture fixture = new ParticipantFixture();
  fixture.projects.add(EdtExtensionUpdateServiceTest.proxy(com._1c.g5.v8.dt.core.platform.IExternalObjectProject.class,
          java.util.Map.of("getParentProject", target.project, "getProject", EdtExtensionUpdateServiceTest.project("Dependent", true))));
  assertThrows(EdtToolException.class, () -> EdtMainConfigurationUpdate.requireParticipantsInactive(fixture.snapshot(), approved));
 }

 @Test public void participantApplicabilityAndIdentityAreRecheckedAtPreImport() throws Exception {
  GuardedFixture target = new GuardedFixture(temporary.newFolder().toPath().toRealPath());
  var approved = target.runtime.prepareConfigurationUpdate("Main", target.base, target.binding());
  for (boolean replaceCollectionMember : new boolean[] {false, true}) {
   ParticipantFixture fixture = new ParticipantFixture();
   var captured = fixture.snapshot();
   FlowProbe probe = new FlowProbe(temporary.newFile().toPath());
   assertThrows(EdtToolException.class, () -> EdtMainConfigurationUpdate.executeFlow(probe.flow, () -> {
    var current = fixture.snapshot();
    EdtMainConfigurationUpdate.requireSameParticipants(captured, current);
    EdtMainConfigurationUpdate.requireParticipantsInactive(current, approved);
   }, guarded -> {
    if (replaceCollectionMember) fixture.members.set(0, new MobileParticipant());
    else fixture.enabled = Boolean.TRUE;
    guarded.collectEdtObjectChanges();
    probe.imports++;
    return new com._1c.g5.v8.dt.platform.services.core.infobases.sync.InfobaseSyncResolution(true);
   }));
   assertEquals(0, probe.imports);
   assertEquals(1, probe.cancels);
  }
 }

 private static final class MobileParticipant { }
 private static final class ExternalParticipant { }
 private static final class ParticipantWrapper {
  private final Object delegate;
  ParticipantWrapper(Object delegate) { this.delegate = delegate; }
  ParticipantWrapper() { delegate = this; }
 }

 private static final class ParticipantFixture {
  final Object carrier = new Object(), mobile = new MobileParticipant(), external = new ExternalParticipant();
  final java.util.List<Object> members = new java.util.ArrayList<>(java.util.List.of(mobile, external));
  final java.util.List<com._1c.g5.v8.dt.core.platform.IExternalObjectProject> projects = new java.util.ArrayList<>();
  Object enabled;
  boolean profileAbsent, profileFailure, inventoryUnknown, inventoryFailure;
  final com._1c.g5.v8.dt.platform.services.core.profiles.IProfile profile;
  final com._1c.g5.v8.dt.platform.services.core.profiles.IProfileProvider provider;
  final com._1c.g5.v8.dt.core.platform.IV8ProjectManager manager;

  ParticipantFixture() {
   var profileType = com._1c.g5.v8.dt.platform.services.core.profiles.IProfile.class;
   profile = (com._1c.g5.v8.dt.platform.services.core.profiles.IProfile) java.lang.reflect.Proxy.newProxyInstance(
           profileType.getClassLoader(), new Class<?>[] {profileType}, (proxy, method, args) -> enabled);
   var providerType = com._1c.g5.v8.dt.platform.services.core.profiles.IProfileProvider.class;
   provider = (com._1c.g5.v8.dt.platform.services.core.profiles.IProfileProvider) java.lang.reflect.Proxy.newProxyInstance(
           providerType.getClassLoader(), new Class<?>[] {providerType}, (proxy, method, args) -> {
            if (profileFailure) throw new IllegalStateException("Profile read unavailable");
            assertEquals("getProfile", method.getName());
            assertEquals("1cv8.pfl", args[1]);
            assertEquals(Boolean.FALSE, args[2]);
            return profileAbsent ? null : profile;
           });
   var managerType = com._1c.g5.v8.dt.core.platform.IV8ProjectManager.class;
   manager = (com._1c.g5.v8.dt.core.platform.IV8ProjectManager) java.lang.reflect.Proxy.newProxyInstance(
           managerType.getClassLoader(), new Class<?>[] {managerType}, (proxy, method, args) -> {
            if (inventoryFailure) throw new IllegalStateException("Project inventory unavailable");
            assertEquals("getProjects", method.getName());
            assertEquals(com._1c.g5.v8.dt.core.platform.IExternalObjectProject.class, args[0]);
            return inventoryUnknown ? null : projects;
           });
  }

  EdtMainConfigurationUpdate.ParticipantIdentity snapshot() {
   return new EdtMainConfigurationUpdate.ParticipantIdentity(carrier, members, members, provider, manager);
  }
 }

 private static class RawConnection { }
 private static final class DesignerConnection extends RawConnection { }
 private static final class OtherRawConnection extends RawConnection { }
 private static class Wrapper {
  private final Object delegate;
  int lifecycleCalls;
  Wrapper(Object delegate) { this.delegate = delegate; }
  Wrapper() { delegate = this; }
  public void ensureConnected() { lifecycleCalls++; }
 }
 private static final class OtherWrapper extends Wrapper {
  OtherWrapper(Object delegate) { super(delegate); }
 }
 private static final class MutableWrapper {
  private Object delegate;
 }

 private static final class FlowProbe {
  final java.nio.file.Path dump;
  final com._1c.g5.v8.dt.platform.services.core.infobases.sync.v2.IUpdateInfobaseFlow flow;
  boolean full, finished;
  int imports, finishes, cancels;
  RuntimeException collectionFailure;
  Object delta = org.apache.commons.lang3.tuple.Triple.of(java.util.Set.of(new Object()), java.util.Set.of(), java.util.Set.of());

  FlowProbe(java.nio.file.Path dump) throws Exception {
   this.dump = dump.toAbsolutePath();
   java.nio.file.Files.writeString(dump, "native-baseline");
   var type = com._1c.g5.v8.dt.platform.services.core.infobases.sync.v2.IUpdateInfobaseFlow.class;
   flow = (com._1c.g5.v8.dt.platform.services.core.infobases.sync.v2.IUpdateInfobaseFlow)
           java.lang.reflect.Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (proxy, method, args) -> {
            switch (method.getName()) {
             case "isFullReloadRequired": return full;
             case "setFullReloadRequired": full = true; return null;
             case "getCurrentConfigDumpInfoPath": return this.dump;
             case "hasSynchronizationInfo": return true;
             case "isFinished": return finished;
             case "finish": finished = true; finishes++; return null;
             case "cancel": finished = true; cancels++; return null;
             case "collectEdtObjectChanges":
              if (collectionFailure != null) throw collectionFailure;
              return delta;
             case "computeInFlow":
              var computation = (com._1c.g5.v8.dt.platform.services.core.infobases.sync.v2.IInfobaseSynchronizationFlow.ComputableWithFlow<?, ?, ?>) args[0];
              Object result = computation.compute();
              @SuppressWarnings("unchecked") var predicate = (java.util.function.Predicate<Object>) args[1];
              if (predicate.test(result)) { finished = true; finishes++; }
              return result;
             default: throw new AssertionError("Unexpected flow operation " + method.getName());
            }
           });
  }
 }

  private void check(boolean requested,boolean required,int full,int incremental)throws Exception {
  var manager=new Manager();var gateway=new EdtRuntimeGateway(){@Override public Object getInfobaseSynchronizationManager(){return manager;}};
  var service=new EdtRuntimeService(gateway){
   @Override protected boolean fullReloadRequired(InfobaseReference ref){return required;}
   @Override protected void fullReloadStarted(InfobaseReference ref){}
   @Override protected void verifyFullReload(IProject p,InfobaseReference r,IProgressMonitor m){}
   @Override protected void fullReloadCompleted(InfobaseReference ref){}
  };
  assertTrue(service.updateInfobase(null,null,true,new NullProgressMonitor(),requested));assertEquals(full,manager.full);assertEquals(incremental,manager.incremental);
 }
}

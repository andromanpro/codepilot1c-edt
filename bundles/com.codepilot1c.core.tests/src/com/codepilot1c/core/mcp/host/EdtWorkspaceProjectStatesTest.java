/*
 * Copyright (c) 2024 Example
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, version 3.
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package com.codepilot1c.core.mcp.host;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.junit.Test;

import com._1c.g5.v8.derived.IDerivedDataManager;
import com._1c.g5.v8.dt.core.ICoreConstants;
import com._1c.g5.v8.dt.core.platform.IDerivedDataManagerProvider;
import com._1c.g5.v8.dt.core.platform.IDtProject;
import com._1c.g5.v8.dt.core.platform.IDtProjectManager;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import com.codepilot1c.core.edt.metadata.EdtMetadataGateway;
import com.codepilot1c.core.edt.metadata.MetadataOperationCode;
import com.codepilot1c.core.edt.metadata.MetadataOperationException;

public class EdtWorkspaceProjectStatesTest {

    @Test
    public void activeProjectRemainsBuildingUntilTheSemanticDerivedDataPredicateIsReady() {
        AtomicBoolean derivedDataReady = new AtomicBoolean(false);
        IProject project = proxy(IProject.class, (object, method, args) -> switch (method.getName()) {
            case "isOpen", "isAccessible" -> Boolean.TRUE; //$NON-NLS-1$
            case "getName" -> "DemoConfDT"; //$NON-NLS-1$ //$NON-NLS-2$
            default -> defaultValue(method.getReturnType());
        });
        IDtProject dtProject = proxy(IDtProject.class,
                (object, method, args) -> defaultValue(method.getReturnType()));
        IDtProjectManager dtProjects = proxy(IDtProjectManager.class, (object, method, args) -> switch (method.getName()) {
            case "getDtProject" -> dtProject; //$NON-NLS-1$
            case "isProjectActive" -> Boolean.TRUE; //$NON-NLS-1$
            default -> defaultValue(method.getReturnType());
        });
        IV8ProjectManager v8Projects = proxy(IV8ProjectManager.class, (object, method, args) ->
            "isServiceContextActive".equals(method.getName()) //$NON-NLS-1$
                    ? Boolean.TRUE : defaultValue(method.getReturnType()));
        IDerivedDataManager derivedData = proxy(IDerivedDataManager.class, (object, method, args) ->
            ("isIdle".equals(method.getName()) || "isAllComputed".equals(method.getName())) //$NON-NLS-1$ //$NON-NLS-2$
                    ? Boolean.valueOf(derivedDataReady.get()) : defaultValue(method.getReturnType()));
        IDerivedDataManagerProvider derivedDataProvider = proxy(IDerivedDataManagerProvider.class,
                (object, method, args) -> "get".equals(method.getName()) //$NON-NLS-1$
                        ? derivedData : defaultValue(method.getReturnType()));
        EdtMetadataGateway gateway = new EdtMetadataGateway() {
            @Override
            public IDtProjectManager getDtProjectManager() {
                return dtProjects;
            }

            @Override
            public IV8ProjectManager getV8ProjectManager() {
                return v8Projects;
            }

            @Override
            public IDerivedDataManagerProvider getDerivedDataManagerProvider() {
                return derivedDataProvider;
            }
        };
        EdtWorkspaceProjectStates states = new EdtWorkspaceProjectStates(gateway, () -> new IProject[] {project});

        assertEquals(List.of(new ProjectReadiness("DemoConfDT", "building")), states.get()); //$NON-NLS-1$ //$NON-NLS-2$

        derivedDataReady.set(true);

        assertEquals(List.of(new ProjectReadiness("DemoConfDT", "ready")), states.get()); //$NON-NLS-1$ //$NON-NLS-2$
    }


    @Test
    public void confirmedGenericProjectDoesNotHoldAReadyNativeProjectPending() {
        IProject nativeProject = project("ReadyNative", ICoreConstants.V8_CONFIGURATION_NATURE, true, true, false);
        IProject genericProject = project("Generic", null, true, true, false);
        ReadinessRuntime runtime = new ReadinessRuntime(nativeProject);

        McpReadiness readiness = runtime.evaluate(genericProject, nativeProject);

        assertTrue(readiness.ready());
        assertEquals(List.of(new ProjectReadiness("ReadyNative", "ready")), readiness.projects());
    }

    @Test
    public void eachSdkSemanticNatureRemainsImportedBeforeDtAdoption() {
        for (String nature : List.of(ICoreConstants.V8_CONFIGURATION_NATURE,
                ICoreConstants.V8_EXTENSION_NATURE, ICoreConstants.V8_EXTERNAL_OBJECTS_NATURE)) {
            IProject nativeProject = project("ImportedNative", nature, true, true, false);
            ReadinessRuntime runtime = new ReadinessRuntime(null);

            McpReadiness readiness = runtime.evaluate(nativeProject);

            assertFalse(nature, readiness.ready());
            assertEquals(nature, "starting", readiness.services());
            assertEquals(nature, List.of(new ProjectReadiness("ImportedNative", "imported")), readiness.projects());
        }
    }

    @Test
    public void readyNativeProjectDoesNotHideAnotherImportedNativeProject() {
        IProject readyProject = project("ReadyNative", ICoreConstants.V8_CONFIGURATION_NATURE, true, true, false);
        IProject importedProject = project("ImportedNative", ICoreConstants.V8_EXTENSION_NATURE, true, true, false);
        ReadinessRuntime runtime = new ReadinessRuntime(readyProject);

        McpReadiness readiness = runtime.evaluate(readyProject, importedProject);

        assertFalse(readiness.ready());
        assertEquals("starting", readiness.services());
        assertEquals(List.of(new ProjectReadiness("ReadyNative", "ready"),
                new ProjectReadiness("ImportedNative", "imported")), readiness.projects());
    }

    @Test
    public void adoptedNativeProjectStillWaitsForDerivedData() {
        IProject nativeProject = project("BuildingNative", ICoreConstants.V8_EXTERNAL_OBJECTS_NATURE, true, true, false);
        ReadinessRuntime runtime = new ReadinessRuntime(nativeProject);
        runtime.derivedDataReady = false;

        McpReadiness readiness = runtime.evaluate(nativeProject);

        assertFalse(readiness.ready());
        assertEquals("starting", readiness.services());
        assertEquals(List.of(new ProjectReadiness("BuildingNative", "building")), readiness.projects());
    }

    @Test
    public void anAlreadyAdoptedDtProjectRemainsEligibleWithoutANatureMatch() {
        IProject adoptedProject = project("Adopted", null, true, true, false);
        ReadinessRuntime runtime = new ReadinessRuntime(adoptedProject);

        McpReadiness readiness = runtime.evaluate(adoptedProject);

        assertTrue(readiness.ready());
        assertEquals(List.of(new ProjectReadiness("Adopted", "ready")), readiness.projects());
    }

    @Test
    public void xtextNatureAloneDoesNotDeclareAnEdtSemanticProject() {
        IProject genericProject = project("GenericXtext", ICoreConstants.XTEXT_NATURE, true, true, false);

        McpReadiness readiness = new ReadinessRuntime(null).evaluate(genericProject);

        assertTrue(readiness.ready());
        assertEquals(List.of(), readiness.projects());
    }

    @Test
    public void anInaccessibleOpenProjectCannotProduceAnEmptyReadySet() {
        IProject inaccessibleProject = project("Unknown", null, true, false, false);

        McpReadiness readiness = new ReadinessRuntime(null).evaluate(inaccessibleProject);

        assertFalse(readiness.ready());
        assertEquals("degraded", readiness.services());
        assertTrue(readiness.reason().contains("projectStatus"));
    }

    @Test
    public void aCoreExceptionDuringNatureLookupCannotPublishReady() {
        IProject brokenProject = project("Unknown", null, true, true, true);

        McpReadiness readiness = new ReadinessRuntime(null).evaluate(brokenProject);

        assertFalse(readiness.ready());
        assertEquals("degraded", readiness.services());
        assertTrue(readiness.reason().contains("projectStatus"));
    }

    @Test
    public void aFailingDtLookupCannotPublishReady() {
        IProject genericProject = project("Generic", null, true, true, false);
        ReadinessRuntime runtime = new ReadinessRuntime(null);
        runtime.dtLookupFails = true;

        McpReadiness readiness = runtime.evaluate(genericProject);

        assertFalse(readiness.ready());
        assertEquals("degraded", readiness.services());
    }

    @Test
    public void anAllGenericWorkspaceReachesReadyWhenEveryGlobalStageIsAvailable() {
        IProject genericProject = project("Generic", null, true, true, false);

        McpReadiness readiness = new ReadinessRuntime(null).evaluate(genericProject);

        assertTrue(readiness.ready());
        assertEquals("ready", readiness.services());
        assertEquals(List.of(), readiness.projects());
    }

    @Test
    public void anAllGenericWorkspaceStillRequiresGlobalEdtServices() {
        IProject genericProject = project("Generic", null, true, true, false);
        ReadinessRuntime runtime = new ReadinessRuntime(null);
        runtime.globalServicesAvailable = false;

        McpReadiness readiness = runtime.evaluate(genericProject);

        assertFalse(readiness.ready());
        assertEquals("starting", readiness.services());
        assertTrue(readiness.reason().contains("edtServices"));
    }

    @Test
    public void closedProjectsRemainOutsideTheSemanticReadinessSet() {
        IProject closedProject = project("Closed", ICoreConstants.V8_CONFIGURATION_NATURE, false, false, false);

        McpReadiness readiness = new ReadinessRuntime(null).evaluate(closedProject);

        assertTrue(readiness.ready());
        assertEquals(List.of(), readiness.projects());
    }

    private static IProject project(String name, String nature, boolean open, boolean accessible, boolean natureFails) {
        return proxy(IProject.class, (object, method, args) -> switch (method.getName()) {
            case "isOpen" -> Boolean.valueOf(open);
            case "isAccessible" -> Boolean.valueOf(accessible);
            case "getName" -> name;
            case "hasNature" -> {
                if (natureFails) {
                    throw new CoreException(new Status(IStatus.ERROR, "readiness-test", "Nature lookup failed"));
                }
                yield Boolean.valueOf(nature != null && nature.equals(args[0]));
            }
            default -> defaultValue(method.getReturnType());
        });
    }

    private static class ReadinessRuntime extends EdtMetadataGateway {
        private final IProject adoptedProject;
        private final IDtProject dtProject = proxy(IDtProject.class,
                (object, method, args) -> defaultValue(method.getReturnType()));
        private boolean derivedDataReady = true;
        private boolean globalServicesAvailable = true;
        private boolean dtLookupFails;

        ReadinessRuntime(IProject adoptedProject) {
            this.adoptedProject = adoptedProject;
        }

        McpReadiness evaluate(IProject... projects) {
            return new McpSemanticReadinessProbe(this, () -> true,
                    new EdtWorkspaceProjectStates(this, () -> projects)).evaluate();
        }

        @Override
        public IDtProjectManager getDtProjectManager() {
            return proxy(IDtProjectManager.class, (object, method, args) -> switch (method.getName()) {
                case "getDtProject" -> {
                    if (dtLookupFails) {
                        throw new IllegalStateException("DT lookup failed");
                    }
                    yield args[0] == adoptedProject ? dtProject : null;
                }
                case "isProjectActive" -> Boolean.TRUE;
                default -> defaultValue(method.getReturnType());
            });
        }

        @Override
        public IV8ProjectManager getV8ProjectManager() {
            return proxy(IV8ProjectManager.class, (object, method, args) ->
                    "isServiceContextActive".equals(method.getName())
                            ? Boolean.TRUE : defaultValue(method.getReturnType()));
        }

        @Override
        public IDerivedDataManagerProvider getDerivedDataManagerProvider() {
            IDerivedDataManager derivedData = proxy(IDerivedDataManager.class, (object, method, args) ->
                    ("isIdle".equals(method.getName()) || "isAllComputed".equals(method.getName()))
                            ? Boolean.valueOf(derivedDataReady) : defaultValue(method.getReturnType()));
            return proxy(IDerivedDataManagerProvider.class, (object, method, args) ->
                    "get".equals(method.getName()) ? derivedData : defaultValue(method.getReturnType()));
        }

        @Override
        public void ensureWorkspaceRuntimeAvailable() {
        }

        @Override
        public void ensureEdtServicesAvailable() {
            if (!globalServicesAvailable) {
                throw new MetadataOperationException(MetadataOperationCode.EDT_SERVICE_UNAVAILABLE,
                        "Test global EDT services unavailable", false);
            }
        }

        @Override
        public void ensureMetadataReadCapability() {
        }
    }

    @SuppressWarnings("unchecked")
    private static <T> T proxy(Class<T> type, java.lang.reflect.InvocationHandler handler) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler);
    }

    private static Object defaultValue(Class<?> returnType) {
        if (returnType == Boolean.TYPE) {
            return Boolean.FALSE;
        }
        if (returnType == Integer.TYPE) {
            return Integer.valueOf(0);
        }
        if (returnType == Long.TYPE) {
            return Long.valueOf(0L);
        }
        return null;
    }
}

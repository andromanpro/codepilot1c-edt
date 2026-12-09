/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.core.edt.lang;

import static org.junit.Assert.*;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.emf.common.util.BasicEList;
import org.eclipse.xtext.nodemodel.impl.NodeModelBuilder;
import org.eclipse.xtext.resource.XtextResource;
import org.junit.Test;

import com._1c.g5.v8.bm.integration.IBmSingleNamespaceTask;
import com._1c.g5.v8.dt.bsl.model.BslFactory;
import com._1c.g5.v8.dt.bsl.model.Module;
import com._1c.g5.v8.dt.bsl.model.Procedure;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com.codepilot1c.core.edt.ast.EdtAstException;
import com.codepilot1c.core.edt.ast.EdtServiceGateway;

public class BslMethodBodiesTest {
    @Test
    public void batchResolvesOneSnapshotAndReportsEveryMissingNameInOrder() {
        Fixture fixture = new Fixture();
        BslMethodBodiesResult result = fixture.service.getMethodBodies(List.of(
                request("First"), request("MissingA"), request("Second"), request("MissingB")));
        assertEquals(1, fixture.resolutions.get());
        assertEquals(1, fixture.collections.get());
        assertEquals(1, fixture.transactions.get());
        assertEquals(List.of("First", "MissingA", "Second", "MissingB"),
                result.methods().stream().map(BslMethodBodiesResult.Entry::name).toList());
        assertEquals("Procedure First()\nEndProcedure\n", result.methods().get(0).result().getText());
        assertEquals(3, result.methods().get(2).result().getStartLine());
        assertEquals("METHOD_NOT_FOUND", result.methods().get(1).error().code());
        assertEquals("METHOD_NOT_FOUND", result.methods().get(3).error().code());
        assertNull(result.methods().get(1).result());
        assertNull(result.methods().get(2).error());
    }

    @Test
    public void batchRejectsDifferentProjectsAndModulesBeforeResolvingAnything() {
        Fixture fixture = new Fixture();
        for (BslMethodBodyRequest other : List.of(new BslMethodBodyRequest("Other", "Module.bsl", "Second", null, 0, null),
                new BslMethodBodyRequest("Demo", "Other.bsl", "Second", null, 0, null))) {
            assertThrows(EdtAstException.class, () -> fixture.service.getMethodBodies(List.of(request("First"), other)));
        }
        assertEquals(0, fixture.resolutions.get());
        assertEquals(0, fixture.transactions.get());
    }

    @Test
    public void singleReadAndBatchReadPreserveTheSameCoordinatesAndText() {
        Fixture fixture = new Fixture();
        BslMethodBodyResult single = fixture.service.getMethodBody(request("Second"));
        BslMethodBodyResult batch = fixture.service.getMethodBodies(List.of(request("Second"))).methods().get(0).result();
        assertEquals(single.getText(), batch.getText());
        assertEquals(single.getStartLine(), batch.getStartLine());
        assertEquals(single.getEndLine(), batch.getEndLine());
    }

    private static BslMethodBodyRequest request(String name) {
        return new BslMethodBodyRequest("Demo", "Module.bsl", name, null, 0, null);
    }

    private static <T> T stub(Class<T> type) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type},
                (proxy, method, args) -> null));
    }

    private static final class Fixture {
        final AtomicInteger resolutions = new AtomicInteger();
        final AtomicInteger collections = new AtomicInteger();
        final AtomicInteger transactions = new AtomicInteger();
        final BslSemanticService service;

        Fixture() {
            String first = "Procedure First()\nEndProcedure\n";
            String second = "Procedure Second()\nEndProcedure\n";
            String text = first + second;
            NodeModelBuilder builder = new NodeModelBuilder();
            var root = builder.newRootNode(text);
            var methods = new BasicEList<com._1c.g5.v8.dt.bsl.model.Method>();
            int offset = 0;
            for (String name : List.of("First", "Second")) {
                Procedure method = BslFactory.eINSTANCE.createProcedure();
                method.setName(name);
                var node = builder.newCompositeNode(null, 0, root);
                int length = name.equals("First") ? first.length() : second.length();
                builder.newLeafNode(offset, length, null, false, null, node);
                builder.associateWithSemanticElement(node, method);
                methods.add(method);
                offset += length;
            }
            Module module = (Module) Proxy.newProxyInstance(Module.class.getClassLoader(), new Class<?>[] {Module.class},
                    (proxy, method, args) -> {
                        if (method.getName().equals("allMethods")) {
                            collections.incrementAndGet();
                            return methods;
                        }
                        return null;
                    });
            IProject project = stub(IProject.class);
            IBmModelManager manager = (IBmModelManager) Proxy.newProxyInstance(IBmModelManager.class.getClassLoader(),
                    new Class<?>[] {IBmModelManager.class}, (proxy, method, args) -> {
                        if (method.getName().equals("executeReadOnlyTask") && args[1] instanceof IBmSingleNamespaceTask<?> task) {
                            transactions.incrementAndGet();
                            return task.execute(null);
                        }
                        return null;
                    });
            EdtServiceGateway gateway = new EdtServiceGateway() {
                @Override public IProject resolveProject(String name) { return project; }
                @Override public IBmModelManager getBmModelManager() { return manager; }
            };
            service = new BslSemanticService(gateway) {
                @Override ModuleContext resolveModuleContext(String projectName, String filePath) {
                    resolutions.incrementAndGet();
                    return new ModuleContext(project, stub(IFile.class), new XtextResource(), module, text);
                }
            };
        }
    }
}

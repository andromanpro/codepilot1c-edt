package com.codepilot1c.core.workspace;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IProjectDescription;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.IWorkspaceRunnable;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.Path;
import org.eclipse.core.runtime.Status;
import org.junit.Test;

public class WorkspaceProjectReferencesServiceTest {

    @Test
    public void inspectSeparatesStaticDynamicAndEffectiveReferencesWithoutWriting() throws Exception {
        Fixture fixture = new Fixture();
        fixture.oracle.staticReferences.add(fixture.existing);
        fixture.oracle.dynamicReferences.add(fixture.dynamic);
        var state = fixture.service.inspect(fixture.workspace, "Oracle");
        assertEquals(List.of("Existing"), state.staticReferences());
        assertEquals(List.of("Dynamic"), state.dynamicReferences());
        assertEquals(List.of("Dynamic", "Existing"), state.effectiveReferences());
        assertEquals(64, state.stateSha256().length());
        assertEquals(0, fixture.writes);
    }

    @Test
    public void dryRunPlansAppendAndLeavesDescriptionUnchanged() throws Exception {
        Fixture fixture = new Fixture();
        fixture.oracle.staticReferences.add(fixture.existing);
        var result = fixture.service.add(fixture.workspace, "Oracle", "YAX", true, null);
        assertEquals(List.of("Existing", "YAX"), result.plannedStaticReferences());
        assertEquals(result.before(), result.after());
        assertTrue(result.dryRun());
        assertFalse(result.changed());
        assertEquals(List.of(fixture.existing), fixture.oracle.staticReferences);
        assertEquals(0, fixture.writes);
    }

    @Test
    public void applyUsesOwnerApiAndPreservesReferenceOrderDynamicReferencesAndDescription() throws Exception {
        Fixture fixture = new Fixture();
        fixture.oracle.staticReferences.addAll(List.of(fixture.existing, fixture.bridge));
        fixture.oracle.dynamicReferences.add(fixture.dynamic);
        String expected = fixture.service.inspect(fixture.workspace, "Oracle").stateSha256();
        var result = fixture.service.add(fixture.workspace, "Oracle", "YAX", false, expected);
        assertTrue(result.changed());
        assertEquals(List.of("Existing", "Bridge", "YAX"), result.after().staticReferences());
        assertEquals(List.of("Dynamic"), result.after().dynamicReferences());
        assertTrue(result.after().effectiveReferences().contains("YAX"));
        assertNotEquals(expected, result.after().stateSha256());
        assertEquals(1, fixture.writes);
        assertEquals("MatchedLargeERP", fixture.oracle.pmfParent);
    }

    @Test
    public void repeatedAddIsIdempotentEvenWithTheOriginalDigest() throws Exception {
        Fixture fixture = new Fixture();
        String expected = fixture.service.inspect(fixture.workspace, "Oracle").stateSha256();
        fixture.service.add(fixture.workspace, "Oracle", "YAX", false, expected);
        var repeated = fixture.service.add(fixture.workspace, "Oracle", "YAX", false, expected);
        assertTrue(repeated.alreadyPresent());
        assertFalse(repeated.changed());
        assertEquals(List.of("YAX"), repeated.after().staticReferences());
        assertEquals(1, fixture.writes);
    }

    @Test
    public void existingDynamicReferenceDoesNotBecomeADuplicateStaticReference() throws Exception {
        Fixture fixture = new Fixture();
        fixture.oracle.dynamicReferences.add(fixture.yax);
        String expected = fixture.service.inspect(fixture.workspace, "Oracle").stateSha256();
        var result = fixture.service.add(fixture.workspace, "Oracle", "YAX", false, expected);
        assertTrue(result.alreadyPresent());
        assertTrue(result.after().staticReferences().isEmpty());
        assertEquals(List.of("YAX"), result.after().dynamicReferences());
        assertEquals(0, fixture.writes);
    }

    @Test
    public void applyRequiresFreshDigest() throws Exception {
        Fixture fixture = new Fixture();
        assertThrows(IllegalArgumentException.class,
                () -> fixture.service.add(fixture.workspace, "Oracle", "YAX", false, null));
        assertThrows(IllegalStateException.class,
                () -> fixture.service.add(fixture.workspace, "Oracle", "YAX", false, "stale"));
        assertEquals(0, fixture.writes);
    }

    @Test
    public void concurrentSourceChangeIsRejectedUnderTheWorkspaceRule() throws Exception {
        Fixture fixture = new Fixture();
        String expected = fixture.service.inspect(fixture.workspace, "Oracle").stateSha256();
        fixture.beforeRun = () -> fixture.oracle.staticReferences.add(fixture.existing);
        assertThrows(IllegalStateException.class,
                () -> fixture.service.add(fixture.workspace, "Oracle", "YAX", false, expected));
        assertEquals(List.of(fixture.existing), fixture.oracle.staticReferences);
        assertEquals(0, fixture.writes);
    }

    @Test
    public void selfAndTransitiveDynamicCyclesAreRejected() {
        Fixture fixture = new Fixture();
        assertThrows(IllegalArgumentException.class,
                () -> fixture.service.add(fixture.workspace, "Oracle", "Oracle", true, null));
        fixture.yax.staticReferences.add(fixture.bridge);
        fixture.bridge.dynamicReferences.add(fixture.oracle);
        assertThrows(IllegalArgumentException.class,
                () -> fixture.service.add(fixture.workspace, "Oracle", "YAX", true, null));
        assertEquals(0, fixture.writes);
    }

    @Test
    public void concurrentDependencyCycleIsRecheckedBeforeWriting() throws Exception {
        Fixture fixture = new Fixture();
        String expected = fixture.service.inspect(fixture.workspace, "Oracle").stateSha256();
        fixture.beforeRun = () -> fixture.yax.staticReferences.add(fixture.oracle);
        assertThrows(IllegalArgumentException.class,
                () -> fixture.service.add(fixture.workspace, "Oracle", "YAX", false, expected));
        assertEquals(0, fixture.writes);
    }

    @Test
    public void missingClosedForeignAndPathInputsAreRejected() {
        Fixture fixture = new Fixture();
        assertThrows(IllegalArgumentException.class,
                () -> fixture.service.add(fixture.workspace, "Oracle", "Missing", true, null));
        fixture.yax.open = false;
        assertThrows(IllegalArgumentException.class,
                () -> fixture.service.add(fixture.workspace, "Oracle", "YAX", true, null));
        fixture.yax.open = true;
        fixture.yax.foreign = true;
        assertThrows(IllegalArgumentException.class,
                () -> fixture.service.add(fixture.workspace, "Oracle", "YAX", true, null));
        assertThrows(IllegalArgumentException.class,
                () -> fixture.service.inspect(fixture.workspace, "../Oracle"));
        assertEquals(0, fixture.writes);
    }

    private static final class Fixture {
        final WorkspaceProjectReferencesService service = new WorkspaceProjectReferencesService();
        final Map<String, Node> nodes = new LinkedHashMap<>();
        final IWorkspaceRoot root;
        final IWorkspace workspace;
        final Node oracle;
        final Node yax;
        final Node existing;
        final Node dynamic;
        final Node bridge;
        Runnable beforeRun = () -> { };
        boolean insideRule;
        int writes;

        Fixture() {
            root = proxy(IWorkspaceRoot.class, (self, method, args) -> {
                Node node = nodes.get(args[0]);
                return node == null ? null : node.project;
            });
            workspace = proxy(IWorkspace.class, (self, method, args) -> switch (method.getName()) {
                case "getRoot" -> root;
                case "validateName" -> ((String) args[0]).matches("[A-Za-z][A-Za-z0-9]*")
                        ? Status.OK_STATUS : Status.CANCEL_STATUS;
                case "run" -> {
                    assertSame(root, args[1]);
                    insideRule = true;
                    try {
                        beforeRun.run();
                        ((IWorkspaceRunnable) args[0]).run(new NullProgressMonitor());
                    } finally {
                        insideRule = false;
                    }
                    yield null;
                }
                default -> null;
            });
            oracle = node("Oracle");
            yax = node("YAX");
            existing = node("Existing");
            dynamic = node("Dynamic");
            bridge = node("Bridge");
        }

        private Node node(String name) {
            Node node = new Node(name);
            nodes.put(name, node);
            return node;
        }

        private final class Node {
            final List<Node> staticReferences = new ArrayList<>();
            final List<Node> dynamicReferences = new ArrayList<>();
            final String pmfParent = "MatchedLargeERP";
            final IProject project;
            boolean open = true;
            boolean foreign;

            Node(String name) {
                project = proxy(IProject.class, (self, method, args) -> switch (method.getName()) {
                    case "getName" -> name;
                    case "exists" -> true;
                    case "isOpen" -> open;
                    case "getWorkspace" -> foreign ? null : workspace;
                    case "getLocation" -> new Path("/workspace/" + name);
                    case "getDescription" -> description();
                    case "getReferencedProjects" -> {
                        LinkedHashSet<IProject> all = new LinkedHashSet<>(Arrays.asList(projects(staticReferences)));
                        all.addAll(Arrays.asList(projects(dynamicReferences)));
                        yield all.toArray(IProject[]::new);
                    }
                    case "setDescription" -> {
                        assertTrue(insideRule);
                        IProjectDescription description = (IProjectDescription) args[0];
                        assertArrayEquals(projects(dynamicReferences), description.getDynamicReferences());
                        assertEquals("keep-description", description.getComment());
                        assertArrayEquals(new String[] {"keep-nature"}, description.getNatureIds());
                        staticReferences.clear();
                        for (IProject reference : description.getReferencedProjects()) {
                            staticReferences.add(nodes.get(reference.getName()));
                        }
                        writes++;
                        yield null;
                    }
                    case "getFile", "getFolder" -> throw new AssertionError("Project files must use their owner");
                    default -> null;
                });
            }

            IProjectDescription description() {
                IProject[][] references = {projects(staticReferences)};
                return proxy(IProjectDescription.class, (self, method, args) -> switch (method.getName()) {
                    case "getReferencedProjects" -> references[0];
                    case "setReferencedProjects" -> { references[0] = (IProject[]) args[0]; yield null; }
                    case "getDynamicReferences" -> projects(dynamicReferences);
                    case "getComment" -> "keep-description";
                    case "getNatureIds" -> new String[] {"keep-nature"};
                    default -> null;
                });
            }
        }

        private IProject[] projects(List<Node> values) {
            return values.stream().map(node -> node.project).toArray(IProject[]::new);
        }
    }

    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type},
                (self, method, args) -> switch (method.getName()) {
                    case "equals" -> self == args[0];
                    case "hashCode" -> System.identityHashCode(self);
                    default -> handler.invoke(self, method, args);
                }));
    }
}

package com.codepilot1c.core.edt.ast;

import static org.junit.Assert.*;
import static com.codepilot1c.core.edt.ast.MetadataDependencyGraph.Direction.*;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.junit.Test;

import com.codepilot1c.core.edt.ast.MetadataDependencyGraph.Edge;
import com.codepilot1c.core.edt.ast.MetadataDependencyGraph.Node;
import com.codepilot1c.core.edt.ast.MetadataDependencyGraph.Options;

public class MetadataDependencyGraphTest {
    private static final Edge AB = new Edge("A", "B", "type");
    private static final Edge BA = new Edge("B", "A", "type");
    private static final Edge CA = new Edge("C", "A", "reference");
    private static final Set<Edge> LINKS = Set.of(AB, BA, CA);

    @Test public void incomingWalkPreservesEdgeDirectionAndFindsCycles() {
        var graph = MetadataDependencyGraph.walk("A", new Options(IN, 2, 5, 10), vertex -> LINKS,
                new LinkedHashSet<>());
        assertEquals(List.of(new Node("A", 0), new Node("B", 1), new Node("C", 1)), graph.nodes());
        assertEquals(Set.of(AB, BA, CA), Set.copyOf(graph.edges()));
        assertEquals(List.of(List.of("A", "B")), graph.cycles());
        assertFalse(graph.partial());
        assertFalse(graph.bslIncluded());
    }

    @Test public void exactBoundaryAndTruncationAreDistinguishable() {
        var exact = MetadataDependencyGraph.walk("A", new Options(OUT, 1, 2, 1), vertex -> LINKS,
                new LinkedHashSet<>());
        assertEquals(List.of(AB), exact.edges());
        assertFalse(exact.partial());
        var clipped = MetadataDependencyGraph.walk("A", new Options(BOTH, 1, 2, 10), vertex -> LINKS,
                new LinkedHashSet<>());
        assertTrue(clipped.partial());
        assertEquals(List.of("node_limit"), clipped.partialReasons());
        assertEquals(Set.of(AB, BA), Set.copyOf(clipped.edges()));
    }
}

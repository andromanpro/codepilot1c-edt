// SPDX-License-Identifier: AGPL-3.0-only
package com.codepilot1c.core.edt.ast;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/** Traverses model relationships with edge directions preserved during an incoming walk. */
public final class MetadataDependencyGraph {
    public enum Direction { IN, OUT, BOTH }

    public record Options(Direction direction, int depth, int maxNodes, int maxEdges) {
        public Options {
            if (direction == null || depth < 1 || depth > 5 || maxNodes < 1 || maxNodes > 1000
                    || maxEdges < 1 || maxEdges > 2000) {
                throw new IllegalArgumentException("Invalid dependency graph direction, depth, or size limit");
            }
        }
    }

    public record Edge(String from, String to, String via) {}
    public record Node(String fqn, int distance) {}
    public record Result(String root, List<Node> nodes, List<Edge> edges, List<List<String>> cycles,
            boolean partial, List<String> partialReasons, boolean bslIncluded) {}

    private MetadataDependencyGraph() {}

    static Result walk(String root, Options options, Function<String, Set<Edge>> neighbors,
            Set<String> partialReasons) {
        var distances = new LinkedHashMap<String, Integer>();
        var edges = new LinkedHashSet<Edge>();
        var queue = new ArrayDeque<String>();
        distances.put(root, 0);
        queue.add(root);
        while (!queue.isEmpty()) {
            String from = queue.remove();
            int level = distances.get(from);
            if (level == options.depth()) continue;
            for (Edge edge : neighbors.apply(from).stream().sorted(Comparator.comparing(Edge::from)
                    .thenComparing(Edge::to).thenComparing(Edge::via)).toList()) {
                String next = neighbor(from, edge, options.direction());
                if (next == null || edges.contains(edge)) continue;
                if (edges.size() == options.maxEdges()) {
                    partialReasons.add("edge_limit");
                    break;
                }
                if (!distances.containsKey(next)) {
                    if (distances.size() == options.maxNodes()) {
                        partialReasons.add("node_limit");
                        continue;
                    }
                    distances.put(next, level + 1);
                    queue.add(next);
                }
                edges.add(edge);
            }
        }
        return new Result(root, distances.entrySet().stream().map(e -> new Node(e.getKey(), e.getValue())).toList(),
                List.copyOf(edges), cycles(distances.keySet(), edges), !partialReasons.isEmpty(),
                List.copyOf(partialReasons), false);
    }

    private static String neighbor(String vertex, Edge edge, Direction direction) {
        if (direction != Direction.IN && vertex.equals(edge.from())) return edge.to();
        if (direction != Direction.OUT && vertex.equals(edge.to())) return edge.from();
        return null;
    }

    private static List<List<String>> cycles(Set<String> nodes, Set<Edge> edges) {
        var forward = new LinkedHashMap<String, Set<String>>();
        var reverse = new LinkedHashMap<String, Set<String>>();
        for (Edge edge : edges) {
            forward.computeIfAbsent(edge.from(), key -> new LinkedHashSet<>()).add(edge.to());
            reverse.computeIfAbsent(edge.to(), key -> new LinkedHashSet<>()).add(edge.from());
        }
        var open = new LinkedHashSet<>(nodes);
        var cycles = new ArrayList<List<String>>();
        while (!open.isEmpty()) {
            String node = open.iterator().next();
            Set<String> component = reachable(node, forward);
            component.retainAll(reachable(node, reverse));
            open.removeAll(component);
            if (component.size() > 1 || forward.getOrDefault(node, Set.of()).contains(node)) {
                cycles.add(component.stream().sorted().toList());
            }
        }
        return List.copyOf(cycles);
    }

    private static Set<String> reachable(String root, Map<String, Set<String>> links) {
        var nodes = new LinkedHashSet<String>();
        var queue = new ArrayDeque<String>();
        nodes.add(root);
        queue.add(root);
        while (!queue.isEmpty()) {
            for (String next : links.getOrDefault(queue.remove(), Set.of())) {
                if (nodes.add(next)) queue.add(next);
            }
        }
        return nodes;
    }
}

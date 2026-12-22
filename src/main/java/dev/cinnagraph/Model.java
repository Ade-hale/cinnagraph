package dev.cinnagraph;

import java.util.*;

final class Node {
    final String id, kind, label;
    final Map<String, String> attrs = new TreeMap<>();
    String confidence = "high";
    /** static | runtime | both — which layer(s) vouch for this node. */
    String provenance = "static";
    Node(String id, String kind, String label) { this.id = id; this.kind = kind; this.label = label; }
}
final class Edge {
    final String from, to, kind, label;
    /** Method on the source class this edge originates from (null = class-level). */
    final String fromMethod;
    /** Method on the target class this edge lands on (null = class-level). */
    final String toMethod;
    String confidence = "high";
    /** static | runtime | both — which layer(s) vouch for this edge. */
    String provenance = "static";
    Edge(String from, String to, String kind, String label) {
        this(from, to, kind, label, null, null);
    }
    Edge(String from, String to, String kind, String label, String fromMethod, String toMethod) {
        this.from = from; this.to = to; this.kind = kind; this.label = label;
        this.fromMethod = fromMethod; this.toMethod = toMethod;
    }
    String key() {
        return from + "|" + to + "|" + kind + "|" + label + "|"
            + (fromMethod == null ? "" : fromMethod) + "|" + (toMethod == null ? "" : toMethod);
    }
}
final class Graph {
    final Map<String, Node> nodes = new LinkedHashMap<>();
    final Map<String, Edge> edges = new LinkedHashMap<>();
    final List<String> warnings = new ArrayList<>();
    /** Intra-class calls: class fqn -> caller method -> callee method names (same class). */
    final Map<String, Map<String, Set<String>>> selfCalls = new HashMap<>();
    /** Declared method names per class node, for Class#method validation. */
    final Map<String, Set<String>> declaredMethods = new HashMap<>();
    /** application.yml/properties (no profile), flattened. */
    final Map<String, String> baseProperties = new HashMap<>();
    /** application-{profile}.yml/properties per profile, flattened. */
    final Map<String, Map<String, String>> profileProperties = new HashMap<>();
    /** Profiles seen in config file names / spring.profiles.active. */
    final Set<String> profiles = new TreeSet<>();
    /** A Spring Security / Sa-Token style config was seen somewhere:
     *  URL-level rules may cover endpoints that carry no annotation. */
    boolean securityConfigPresent;
    /** Static facts the runtime layer contradicted. Superseded edges are
     *  removed from {@link #edges} and explained here, never silently dropped. */
    final List<Map<String, String>> conflicts = new ArrayList<>();
    /** Merge counters (both/runtimeOnly/staticOnly/conflicts); null = no merge. */
    Map<String, Integer> mergeReport;
    int filesScanned;
    long scanMillis;
    Node node(String id, String kind, String label) {
        return nodes.computeIfAbsent(id, k -> new Node(id, kind, label));
    }
    void edge(String from, String to, String kind, String label) { edge(from, to, kind, label, "high"); }
    void edge(String from, String to, String kind, String label, String conf) {
        edge(from, to, kind, label, conf, null, null);
    }
    void edgeM(String from, String to, String kind, String label, String fromMethod, String toMethod) {
        edge(from, to, kind, label, "high", fromMethod, toMethod);
    }
    void edge(String from, String to, String kind, String label, String conf,
              String fromMethod, String toMethod) {
        if (from.equals(to) && kind.equals("injects")) return;
        Edge e = new Edge(from, to, kind, label, fromMethod, toMethod);
        e.confidence = conf;
        Edge old = edges.putIfAbsent(e.key(), e);
        if (old == null) edgeAdded();
        else if (conf.equals("high")) old.confidence = "high";
    }
    private Map<String, List<Edge>> outIndex, inIndex;
    void edgeAdded() { outIndex = null; inIndex = null; }
    List<Edge> out(String id) {
        if (outIndex == null) {
            outIndex = new HashMap<>();
            edges.values().forEach(e -> outIndex.computeIfAbsent(e.from, k -> new ArrayList<>()).add(e));
        }
        return outIndex.getOrDefault(id, List.of());
    }
    List<Edge> in(String id) {
        if (inIndex == null) {
            inIndex = new HashMap<>();
            edges.values().forEach(e -> inIndex.computeIfAbsent(e.to, k -> new ArrayList<>()).add(e));
        }
        return inIndex.getOrDefault(id, List.of());
    }
}
final class Json {
    static String esc(String s) {
        StringBuilder b = new StringBuilder();
        for (char c : s.toCharArray()) {
            switch (c) {
                case '"' -> b.append("\\\"");
                case '\\' -> b.append("\\\\");
                case '\n' -> b.append("\\n");
                case '\r' -> b.append("\\r");
                case '\t' -> b.append("\\t");
                default -> { if (c < 0x20) b.append(String.format("\\u%04x", (int) c)); else b.append(c); }
            }
        }
        return b.toString();
    }
    static String graph(Graph g, String root) {
        StringBuilder b = new StringBuilder();
        b.append("{\n  \"tool\": \"cinnagraph\", \"version\": \"1.0.0\", \"root\": \"")
         .append(esc(root)).append("\",\n  \"stats\": {\"files\": ").append(g.filesScanned)
         .append(", \"scanMillis\": ").append(g.scanMillis)
         .append(", \"nodes\": ").append(g.nodes.size())
         .append(", \"edges\": ").append(g.edges.size())
         .append(", \"warnings\": ").append(g.warnings.size()).append("},\n  \"nodes\": [\n");
        int i = 0;
        for (Node n : g.nodes.values()) {
            b.append("    {\"id\": \"").append(esc(n.id)).append("\", \"kind\": \"").append(n.kind)
             .append("\", \"label\": \"").append(esc(n.label)).append("\", \"confidence\": \"")
             .append(n.confidence).append("\", \"provenance\": \"").append(n.provenance)
             .append("\", \"attrs\": {");
            int j = 0;
            for (var e : n.attrs.entrySet()) {
                if (j++ > 0) b.append(", ");
                b.append('"').append(esc(e.getKey())).append("\": \"").append(esc(e.getValue())).append('"');
            }
            b.append("}}").append(++i < g.nodes.size() ? ",\n" : "\n");
        }
        b.append("  ],\n  \"edges\": [\n");
        i = 0;
        for (Edge e : g.edges.values()) {
            b.append("    {\"from\": \"").append(esc(e.from)).append("\", \"to\": \"").append(esc(e.to))
             .append("\", \"kind\": \"").append(e.kind).append("\", \"label\": \"").append(esc(e.label))
             .append("\", \"confidence\": \"").append(e.confidence)
             .append("\", \"provenance\": \"").append(e.provenance).append('"');
            if (e.fromMethod != null) b.append(", \"fromMethod\": \"").append(esc(e.fromMethod)).append('"');
            if (e.toMethod != null) b.append(", \"toMethod\": \"").append(esc(e.toMethod)).append('"');
            b.append('}').append(++i < g.edges.size() ? ",\n" : "\n");
        }
        b.append("  ],\n  \"warnings\": [");
        for (int k = 0; k < g.warnings.size(); k++) {
            if (k > 0) b.append(", ");
            b.append('"').append(esc(g.warnings.get(k))).append('"');
        }
        b.append("]");
        if (g.mergeReport != null) {
            b.append(",\n  \"merge\": {");
            int k = 0;
            for (var e : new TreeMap<>(g.mergeReport).entrySet()) {
                if (k++ > 0) b.append(", ");
                b.append('"').append(e.getKey()).append("\": ").append(e.getValue());
            }
            b.append("},\n  \"conflicts\": [");
            for (int c = 0; c < g.conflicts.size(); c++) {
                if (c > 0) b.append(", ");
                b.append("{");
                int j = 0;
                for (var e : g.conflicts.get(c).entrySet()) {
                    if (j++ > 0) b.append(", ");
                    b.append('"').append(esc(e.getKey())).append("\": \"")
                     .append(esc(e.getValue())).append('"');
                }
                b.append("}");
            }
            b.append("]");
        }
        b.append("\n}\n");
        return b.toString();
    }
}

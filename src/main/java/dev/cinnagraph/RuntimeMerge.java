package dev.cinnagraph;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/**
 * Merge runtime facts (from the optional -javaagent dump) into the static
 * graph. The switch is off by default: without --runtime the graph is
 * exactly the static one. With it, the rules are fixed:
 *
 *   both         same edge in both layers: deduped, provenance=both,
 *                confidence raised to high
 *   runtime-only dynamic proxy targets, actual intercepted methods,
 *                resolved injections: added, provenance=runtime
 *   static-only  kept as-is, provenance=static
 *   conflict     runtime wins. The static edge is removed from the graph
 *                and explained in the conflicts list — never silently
 *                dropped, never silently kept.
 *
 * A runtime file that is corrupt, from another tool/version, stale, or
 * plainly from a different project (no bean class overlaps the scanned
 * graph) is rejected outright: no half-merged graph is ever produced.
 */
final class RuntimeMerge {
    static final long DEFAULT_MAX_AGE_HOURS = 168; // one week
    private static final List<String> FRAMEWORK_PREFIXES = List.of(
        "org.springframework.", "java.", "jakarta.", "javax.", "jdk.",
        "com.sun.", "org.apache.", "org.slf4j.", "ch.qos.", "org.aspectj.",
        "io.micrometer.", "org.hibernate.", "com.zaxxer.", "org.mybatis.");

    record Bean(String name, String className, String actualClass, String targetClass,
                String proxy, boolean instantiated) {
        String effectiveClass() {
            if (targetClass != null) return targetClass;
            if (actualClass != null && !actualClass.contains("$$")
                    && !actualClass.startsWith("jdk.proxy")) return actualClass;
            return className;
        }
    }

    static Map<String, Integer> merge(Graph g, Path runtimeFile, long maxAgeHours)
            throws IOException {
        Map<String, Object> root = load(runtimeFile, maxAgeHours);
        List<Bean> beans = beans(root);
        if (beans.isEmpty())
            throw new IOException("runtime file has no beans — was the agent attached "
                + "to a Spring application? refusing to merge: " + runtimeFile);
        Set<String> runtimeClasses = new TreeSet<>();
        Map<String, Bean> beanByName = new LinkedHashMap<>();
        Map<String, String> classByBean = new HashMap<>();
        for (Bean b : beans) {
            beanByName.put(b.name(), b);
            String eff = b.effectiveClass();
            if (eff != null) {
                runtimeClasses.add(eff);
                classByBean.put(b.name(), eff);
            }
            if (b.className() != null) runtimeClasses.add(b.className());
            if (b.targetClass() != null) runtimeClasses.add(b.targetClass());
        }
        long overlap = runtimeClasses.stream().filter(g.nodes::containsKey).count();
        if (overlap == 0)
            throw new IOException("runtime file does not match this project: none of its "
                + runtimeClasses.size() + " bean classes appear in the scanned graph; "
                + "refusing to merge: " + runtimeFile);

        markNodes(g, beans, runtimeClasses);
        mergeIntercepts(g, root);
        mergeDependencies(g, root, classByBean);
        supersedeUnchosenImpls(g, runtimeClasses);
        supersedeAbsentBeans(g, runtimeClasses);
        supersedeUnconfirmedIntercepts(g, root, runtimeClasses);

        int both = 0, runtimeOnly = 0, staticOnly = 0;
        for (Edge e : g.edges.values()) {
            switch (e.provenance) {
                case "both" -> both++;
                case "runtime" -> runtimeOnly++;
                default -> staticOnly++;
            }
        }
        Map<String, Integer> report = new LinkedHashMap<>();
        report.put("both", both);
        report.put("runtimeOnly", runtimeOnly);
        report.put("staticOnly", staticOnly);
        report.put("conflicts", g.conflicts.size());
        g.mergeReport = report;
        return report;
    }

    static String renderReport(Map<String, Integer> r) {
        return "runtime merge: both=" + r.get("both") + " runtime-only=" + r.get("runtimeOnly")
            + " static-only=" + r.get("staticOnly") + " conflicts=" + r.get("conflicts")
            + " (runtime wins conflicts; superseded static edges are listed in graph.json)\n";
    }

    // ---------- loading & validation ----------

    static Map<String, Object> load(Path file, long maxAgeHours) throws IOException {
        if (!Files.isRegularFile(file))
            throw new IOException("runtime file not found: " + file);
        if (Files.size(file) > 64L * 1024 * 1024)
            throw new IOException("runtime file too large (>64MB): " + file);
        Object parsed;
        try {
            parsed = new JsonParser(Files.readString(file)).parse();
        } catch (IOException | RuntimeException e) {
            throw new IOException("runtime file is corrupt (invalid JSON): " + file
                + " — " + e.getMessage());
        }
        if (!(parsed instanceof Map<?, ?> map))
            throw new IOException("runtime file is corrupt (not a JSON object): " + file);
        Map<String, Object> root = new LinkedHashMap<>();
        map.forEach((k, v) -> root.put(String.valueOf(k), v));
        if (!"cinnagraph".equals(root.get("tool")))
            throw new IOException("runtime file was not produced by cinnagraph: " + file);
        Object ver = root.get("runtimeVersion");
        if (!(ver instanceof Number n) || n.intValue() != 1)
            throw new IOException("runtime file version mismatch (expected runtimeVersion 1, got "
                + ver + "); re-dump with this cinnagraph jar: " + file);
        Object gen = root.get("generatedAt");
        if (!(gen instanceof Number ts))
            throw new IOException("runtime file has no generatedAt timestamp: " + file);
        long ageMs = System.currentTimeMillis() - ts.longValue();
        if (ageMs < -5 * 60_000)
            throw new IOException("runtime file timestamp is in the future; refusing: " + file);
        if (ageMs > maxAgeHours * 3_600_000L)
            throw new IOException("runtime file is stale (" + (ageMs / 3_600_000)
                + "h old, limit " + maxAgeHours + "h); re-run the app with the agent "
                + "or pass --runtime-max-age-hours: " + file);
        return root;
    }

    static List<Bean> beans(Map<String, Object> root) {
        List<Bean> out = new ArrayList<>();
        for (Object o : GraphDiff.list(root.get("beans"))) {
            if (!(o instanceof Map<?, ?> m)) continue;
            out.add(new Bean(
                GraphDiff.str(m.get("name")),
                GraphDiff.strOrNull(m.get("className")),
                GraphDiff.strOrNull(m.get("actualClass")),
                GraphDiff.strOrNull(m.get("targetClass")),
                GraphDiff.strOrNull(m.get("proxy")),
                "true".equals(GraphDiff.str(m.get("instantiated")))));
        }
        return out;
    }

    static boolean framework(String className) {
        return className == null || FRAMEWORK_PREFIXES.stream().anyMatch(className::startsWith);
    }

    // ---------- merge steps ----------

    static void markNodes(Graph g, List<Bean> beans, Set<String> runtimeClasses) {
        for (Bean b : beans) {
            String eff = b.effectiveClass();
            if (eff == null) continue;
            Node n = g.nodes.get(eff);
            if (n != null) {
                n.provenance = "both";
                n.confidence = "high";
                n.attrs.put("runtimeBean", b.name());
                if (b.proxy() != null && !b.proxy().equals("none"))
                    n.attrs.put("runtimeProxy", b.proxy());
                n.attrs.put("runtimeInstantiated", String.valueOf(b.instantiated()));
            } else if (!framework(eff)) {
                Node rn = g.node(eff, "bean", eff.substring(eff.lastIndexOf('.') + 1));
                rn.provenance = "runtime";
                rn.attrs.put("runtimeBean", b.name());
                if (b.proxy() != null && !b.proxy().equals("none"))
                    rn.attrs.put("runtimeProxy", b.proxy());
            }
        }
    }

    static void mergeIntercepts(Graph g, Map<String, Object> root) {
        for (Object o : GraphDiff.list(root.get("intercepts"))) {
            if (!(o instanceof Map<?, ?> m)) continue;
            String aspect = GraphDiff.str(m.get("aspectClass"));
            String target = GraphDiff.str(m.get("targetClass"));
            String method = GraphDiff.strOrNull(m.get("method"));
            if (aspect.isBlank() || target.isBlank()) continue;
            if (!g.nodes.containsKey(aspect) && framework(aspect)) continue;
            ensureNode(g, aspect);
            ensureNode(g, target);
            addOrConfirm(g, aspect, target, "intercepts", "@runtime", null, method);
        }
    }

    static void mergeDependencies(Graph g, Map<String, Object> root,
                                  Map<String, String> classByBean) {
        if (!(root.get("dependencies") instanceof Map<?, ?> deps)) return;
        // static implemented-by: iface -> impls, for injection resolution
        Map<String, Set<String>> implsOf = new HashMap<>();
        for (Edge e : g.edges.values())
            if (e.kind.equals("implemented-by"))
                implsOf.computeIfAbsent(e.from, k -> new HashSet<>()).add(e.to);
        for (var entry : deps.entrySet()) {
            String fromClass = classByBean.get(String.valueOf(entry.getKey()));
            if (fromClass == null || !g.nodes.containsKey(fromClass)) continue;
            for (Object depName : GraphDiff.list(entry.getValue())) {
                String toClass = classByBean.get(GraphDiff.str(depName));
                if (toClass == null || toClass.equals(fromClass)) continue;
                if (!g.nodes.containsKey(toClass) && framework(toClass)) continue;
                ensureNode(g, toClass);
                // static injection to an interface that runtime resolved to
                // this implementation: runtime is more specific and wins
                List<Edge> supersede = new ArrayList<>();
                for (Edge e : g.out(fromClass))
                    if (e.kind.equals("injects") && !e.to.equals(toClass)
                            && implsOf.getOrDefault(e.to, Set.of()).contains(toClass))
                        supersede.add(e);
                for (Edge e : supersede)
                    supersede(g, e, "runtime resolves this injection to " + toClass
                        + " (static graph pointed at the interface " + e.to + ")");
                addOrConfirm(g, fromClass, toClass, "injects", "runtime dependency", null, null);
            }
        }
    }

    /** Interface with several static impls but exactly one present at runtime:
     *  the others were not chosen — supersede their implemented-by edges. */
    static void supersedeUnchosenImpls(Graph g, Set<String> runtimeClasses) {
        Map<String, List<Edge>> byIface = new HashMap<>();
        for (Edge e : new ArrayList<>(g.edges.values()))
            if (e.kind.equals("implemented-by"))
                byIface.computeIfAbsent(e.from, k -> new ArrayList<>()).add(e);
        for (var entry : byIface.entrySet()) {
            List<Edge> edges = entry.getValue();
            List<Edge> present = edges.stream()
                .filter(e -> runtimeClasses.contains(e.to)).toList();
            if (present.size() == 1 && edges.size() > 1) {
                for (Edge e : edges) {
                    if (e == present.get(0)) {
                        e.provenance = "both";
                        e.confidence = "high";
                    } else {
                        supersede(g, e, "runtime chose " + present.get(0).to
                            + " for " + entry.getKey() + "; " + e.to
                            + " is not a bean in the running application");
                    }
                }
            } else {
                for (Edge e : present) { e.provenance = "both"; e.confidence = "high"; }
            }
        }
    }

    /** Conditional/profile beans and aspects the runtime never created:
     *  their outgoing static edges describe wiring that does not exist. */
    static void supersedeAbsentBeans(Graph g, Set<String> runtimeClasses) {
        for (Node n : new ArrayList<>(g.nodes.values())) {
            if (runtimeClasses.contains(n.id)) continue;
            boolean conditional = n.attrs.containsKey("conditionalOnProperty")
                || n.attrs.containsKey("profile");
            boolean aspect = "true".equals(n.attrs.get("aspect"));
            if (!conditional && !aspect) continue;
            if (n.kind.equals("endpoint") || n.kind.equals("table") || n.kind.equals("topic"))
                continue;
            n.attrs.put("runtimeAbsent", "true");
            String reason = aspect
                ? "aspect " + n.id + " is not a bean in the running application"
                : "conditional bean " + n.id + " was not created at runtime "
                    + "(condition/profile did not match)";
            for (Edge e : new ArrayList<>(g.out(n.id)))
                supersede(g, e, reason);
        }
    }

    /** Static intercepts the runtime advisor chain does not contain, for an
     *  aspect that is present and does intercept other things: the pointcut
     *  reading was wrong, runtime wins. */
    static void supersedeUnconfirmedIntercepts(Graph g, Map<String, Object> root,
                                               Set<String> runtimeClasses) {
        Set<String> runtimeHits = new HashSet<>();
        Set<String> aspectsWithHits = new HashSet<>();
        for (Object o : GraphDiff.list(root.get("intercepts"))) {
            if (!(o instanceof Map<?, ?> m)) continue;
            String aspect = GraphDiff.str(m.get("aspectClass"));
            aspectsWithHits.add(aspect);
            runtimeHits.add(aspect + "|" + GraphDiff.str(m.get("targetClass"))
                + "|" + GraphDiff.str(m.get("method")));
        }
        for (Edge e : new ArrayList<>(g.edges.values())) {
            if (!e.kind.equals("intercepts") || !e.provenance.equals("static")) continue;
            if (!runtimeClasses.contains(e.from) || !aspectsWithHits.contains(e.from)) continue;
            boolean confirmed = runtimeHits.stream().anyMatch(h -> {
                String[] parts = h.split("\\|", -1);
                return parts[0].equals(e.from) && parts[1].equals(e.to)
                    && (e.toMethod == null || Main.methodMatches(e.toMethod, parts[2]));
            });
            if (!confirmed)
                supersede(g, e, "runtime advisor chain for " + e.from
                    + " does not intercept " + e.to
                    + (e.toMethod == null ? "" : "#" + e.toMethod)
                    + "; static pointcut reading superseded");
        }
    }

    // ---------- helpers ----------

    static void ensureNode(Graph g, String className) {
        if (g.nodes.containsKey(className)) return;
        Node n = g.node(className, "bean",
            className.substring(className.lastIndexOf('.') + 1));
        n.provenance = "runtime";
    }

    /** Add a runtime edge, or confirm the matching static one (provenance=both). */
    static void addOrConfirm(Graph g, String from, String to, String kind, String label,
                             String fromMethod, String toMethod) {
        for (Edge e : g.out(from)) {
            if (!e.to.equals(to) || !e.kind.equals(kind)) continue;
            boolean methodOk = toMethod == null || e.toMethod == null
                || Main.methodMatches(toMethod, e.toMethod)
                || Main.methodMatches(e.toMethod, toMethod);
            if (!methodOk) continue;
            e.provenance = e.provenance.equals("runtime") ? "runtime" : "both";
            e.confidence = "high";
            return;
        }
        Edge e = new Edge(from, to, kind, label, fromMethod, toMethod);
        e.provenance = "runtime";
        e.confidence = "high";
        if (g.edges.putIfAbsent(e.key(), e) == null) g.edgeAdded();
    }

    static void supersede(Graph g, Edge e, String reason) {
        if (g.edges.remove(e.key()) == null) return;
        g.edgeAdded();
        Map<String, String> conflict = new LinkedHashMap<>();
        conflict.put("type", "superseded");
        conflict.put("from", e.from);
        conflict.put("to", e.to);
        conflict.put("kind", e.kind);
        conflict.put("label", e.label);
        if (e.fromMethod != null) conflict.put("fromMethod", e.fromMethod);
        if (e.toMethod != null) conflict.put("toMethod", e.toMethod);
        conflict.put("reason", reason);
        g.conflicts.add(conflict);
    }
}

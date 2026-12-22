package dev.cinnagraph;

import java.util.*;

/**
 * dead-code: report-only sweep for methods and mapper statements nothing
 * in the graph reaches. It never deletes and never claims certainty —
 * every finding carries a confidence and the usual false-positive
 * reasons (reflection, framework callbacks, external callers), because
 * a static graph cannot see those. Entry points the framework calls
 * (handlers, listeners, scheduled jobs, @Bean definitions) count as
 * used; lifecycle/accessor boilerplate is skipped, not reported.
 */
final class DeadCode {
    record Finding(String nodeId, String kind, String label, String method,
                   String confidence, String reason) {
        String display() { return kind + " " + label + "#" + method; }
    }
    static final class Result {
        final List<Finding> unusedMethods = new ArrayList<>();
        final List<Finding> unusedStatements = new ArrayList<>();
        final List<Finding> unreachedBeans = new ArrayList<>();
        int methodsChecked, statementsChecked, beansChecked, skippedFramework;
        int total() { return unusedMethods.size() + unusedStatements.size() + unreachedBeans.size(); }
    }

    /** Kinds whose declared methods are swept. Controllers are in: a
     *  handler is an entry point, a helper nobody calls is still dead. */
    static final Set<String> METHOD_KINDS =
        Set.of("service", "component", "bean", "controller", "config", "feign", "dubbo");
    /** Called by the framework/container, not by graph edges. */
    static final Set<String> FRAMEWORK_NAMES = Set.of(
        "main", "init", "destroy", "close", "run", "call", "afterPropertiesSet",
        "onApplicationEvent", "setApplicationContext", "setBeanName", "setBeanFactory",
        "commence", "doFilterInternal", "preHandle", "postHandle", "afterCompletion",
        "addInterceptors", "addResourceHandlers", "addCorsMappings", "addViewControllers",
        "postProcessBeanFactory", "postProcessBeforeInitialization",
        "postProcessAfterInitialization", "onLogoutSuccess", "supports", "handle",
        "loadUserByUsername",
        "equals", "hashCode", "toString", "clone", "compareTo", "finalize");
    static final String FP_REASON =
        "no caller in graph; may still be reached via reflection, AOP proxies, "
        + "SpEL strings, ApplicationContext lookups, framework callbacks "
        + "or callers outside this repo";

    static Result analyze(Graph g) {
        Result r = new Result();
        Map<String, Set<String>> called = calledMethods(g);
        Set<String> injected = new HashSet<>();
        for (Edge e : g.edges.values())
            if (Set.of("injects", "dubbo-ref", "defines", "implemented-by").contains(e.kind))
                injected.add(e.to);
        // entry classes: anything with an incoming handled/consumed/trigger
        // edge is reached even if nobody injects it
        Set<String> entered = new HashSet<>();
        for (Edge e : g.edges.values())
            if (Set.of("handled-by", "consumed-by", "triggers").contains(e.kind))
                entered.add(e.to);

        List<Node> nodes = new ArrayList<>(g.nodes.values());
        nodes.sort(Comparator.comparing(n -> n.id));
        for (Node n : nodes) {
            Set<String> declared = g.declaredMethods.getOrDefault(n.id, Set.of());
            if (n.kind.equals("mapper") || n.kind.equals("repository")) {
                for (String m : new TreeSet<>(declared)) {
                    r.statementsChecked++;
                    if (!isCalled(called.getOrDefault(n.id, Set.of()), m))
                        r.unusedStatements.add(new Finding(n.id, n.kind, n.label, m,
                            statementConfidence(g, n), FP_REASON));
                }
                continue;
            }
            if (!METHOD_KINDS.contains(n.kind)) continue;
            // @Configuration classes are instantiated by the container
            // itself; "nothing injects it" is their normal state
            boolean beanLike = Set.of("service", "component", "bean").contains(n.kind);
            if (beanLike) {
                r.beansChecked++;
                if (!injected.contains(n.id) && !entered.contains(n.id)
                        && !n.attrs.containsKey("aspect") && !n.attrs.containsKey("advice")
                        && g.in(n.id).stream().noneMatch(e -> !e.from.equals(n.id)))
                    r.unreachedBeans.add(new Finding(n.id, n.kind, n.label, "(whole bean)",
                        n.confidence.equals("high") ? "medium" : "low",
                        "nothing injects or enters this bean; may be looked up via "
                        + "ApplicationContext, reflection or an external module"));
            }
            // an interface with implementations: the impl finding covers
            // the pair; reporting both is noise
            if (g.out(n.id).stream().anyMatch(e -> e.kind.equals("implemented-by"))) continue;
            Set<String> framework = new HashSet<>(Arrays.asList(
                n.attrs.getOrDefault("frameworkMethods", "").split(",")));
            for (String m : new TreeSet<>(declared)) {
                String name = Main.methodName(m);
                if (FRAMEWORK_NAMES.contains(name) || isAccessor(name)
                        || framework.contains(name) || n.attrs.containsKey("aspect")) {
                    r.skippedFramework++;
                    continue;
                }
                r.methodsChecked++;
                if (!isCalled(called.getOrDefault(n.id, Set.of()), m))
                    r.unusedMethods.add(new Finding(n.id, n.kind, n.label, m,
                        methodConfidence(g, n, m), FP_REASON));
            }
        }
        Comparator<Finding> byDisplay = Comparator.comparing(Finding::display);
        r.unusedMethods.sort(byDisplay);
        r.unusedStatements.sort(byDisplay);
        r.unreachedBeans.sort(byDisplay);
        return r;
    }

    /** Methods reached per class node, from every edge kind that implies
     *  a call or a framework entry, plus intra-class self calls. A call
     *  into an interface also marks the same method on implementations. */
    static Map<String, Set<String>> calledMethods(Graph g) {
        Map<String, Set<String>> called = new HashMap<>();
        for (Edge e : g.edges.values()) {
            if (e.toMethod != null && !e.kind.equals("async"))
                called.computeIfAbsent(e.to, k -> new HashSet<>()).add(e.toMethod);
            // @Bean definitions, cache/async annotated methods are invoked
            // by the container/proxy even with no visible caller
            if (e.fromMethod != null
                    && Set.of("defines", "caches", "evicts", "async").contains(e.kind))
                called.computeIfAbsent(e.from, k -> new HashSet<>()).add(e.fromMethod);
        }
        g.selfCalls.forEach((id, byCaller) -> byCaller.values().forEach(callees ->
            called.computeIfAbsent(id, k -> new HashSet<>()).addAll(callees)));
        for (Node n : g.nodes.values()) {
            String fw = n.attrs.get("frameworkMethods");
            if (fw != null) called.computeIfAbsent(n.id, k -> new HashSet<>())
                .addAll(Arrays.asList(fw.split(",")));
        }
        // interface call -> implementation method is alive
        for (Edge e : g.edges.values())
            if (e.kind.equals("implemented-by"))
                called.computeIfAbsent(e.to, k -> new HashSet<>())
                    .addAll(called.getOrDefault(e.from, Set.of()));
        return called;
    }

    static boolean isCalled(Set<String> called, String method) {
        return called.stream().anyMatch(c -> Main.methodMatches(method, c)
            || Main.methodMatches(c, method));
    }

    static boolean isAccessor(String name) {
        return name.matches("(get|set|is)[A-Z].*");
    }

    /** Public API surface (feign/dubbo interfaces, multi-impl services)
     *  may be called from outside the repo: lower the confidence. */
    static String methodConfidence(Graph g, Node n, String method) {
        if (Set.of("feign", "dubbo").contains(n.kind)) return "low";
        if (n.attrs.containsKey("protocol")) return "low";
        // components/configs are where filters, interceptors, aspects
        // and other framework callbacks live: never high confidence
        if (Set.of("component", "config").contains(n.kind)) return "medium";
        return n.confidence.equals("high") ? "high" : "medium";
    }
    static String statementConfidence(Graph g, Node n) {
        // BaseMapper/IService generic CRUD runs without a statement edge
        boolean generic = g.out(n.id).stream().anyMatch(e -> e.kind.equals("maps-to"));
        if (generic) return "low";
        return n.confidence.equals("high") ? "high" : "medium";
    }

    // ---------- rendering ----------

    static String renderText(Result r) {
        StringBuilder b = new StringBuilder();
        b.append("dead-code report (report only, nothing deleted): ")
         .append(r.total()).append(" findings — ")
         .append(r.unusedMethods.size()).append(" unused methods of ")
         .append(r.methodsChecked).append(" checked, ")
         .append(r.unusedStatements.size()).append(" unused mapper statements of ")
         .append(r.statementsChecked).append(", ")
         .append(r.unreachedBeans.size()).append(" unreached beans of ")
         .append(r.beansChecked).append(" (")
         .append(r.skippedFramework).append(" framework/accessor methods skipped)\n");
        section(b, "unused methods", r.unusedMethods);
        section(b, "unused mapper statements", r.unusedStatements);
        section(b, "unreached beans", r.unreachedBeans);
        if (r.total() > 0)
            b.append("note: ").append(FP_REASON).append(".\n");
        return b.toString();
    }
    static void section(StringBuilder b, String title, List<Finding> findings) {
        if (findings.isEmpty()) return;
        b.append(title).append(" (").append(findings.size()).append("):\n");
        findings.forEach(f -> b.append("  ").append(f.display())
            .append("  [").append(f.confidence()).append("]  (").append(f.nodeId()).append(")\n"));
    }

    static String renderMarkdown(Result r) {
        StringBuilder b = new StringBuilder();
        b.append("## Cinnagraph dead-code report\n\n");
        b.append("Report only — nothing deleted. **").append(r.total()).append(" findings**: ")
         .append(r.unusedMethods.size()).append(" unused methods of ").append(r.methodsChecked)
         .append(" checked, ").append(r.unusedStatements.size())
         .append(" unused mapper statements of ").append(r.statementsChecked).append(", ")
         .append(r.unreachedBeans.size()).append(" unreached beans of ").append(r.beansChecked)
         .append(". ").append(r.skippedFramework).append(" framework/accessor methods skipped.\n");
        mdSection(b, "Unused methods", r.unusedMethods);
        mdSection(b, "Unused mapper statements", r.unusedStatements);
        mdSection(b, "Unreached beans", r.unreachedBeans);
        if (r.total() > 0)
            b.append("\n_Every finding may still be reached via reflection, AOP proxies, "
                + "framework callbacks or callers outside this repo. Check before deleting._\n");
        b.append("\n_Generated by `cinnagraph dead-code`._\n");
        return b.toString();
    }
    static void mdSection(StringBuilder b, String title, List<Finding> findings) {
        if (findings.isEmpty()) return;
        b.append("\n### ").append(title).append(" (").append(findings.size()).append(")\n\n");
        b.append("| Finding | Confidence | Why it might be wrong |\n|---|---|---|\n");
        findings.forEach(f -> b.append("| `").append(f.display()).append("` | ")
            .append(f.confidence()).append(" | ").append(f.reason()).append(" |\n"));
    }

    static String renderJson(Result r) {
        StringBuilder b = new StringBuilder();
        b.append("{\"checked\": {\"methods\": ").append(r.methodsChecked)
         .append(", \"statements\": ").append(r.statementsChecked)
         .append(", \"beans\": ").append(r.beansChecked)
         .append(", \"skippedFramework\": ").append(r.skippedFramework)
         .append("}, \"unusedMethods\": ").append(findingsJson(r.unusedMethods))
         .append(", \"unusedStatements\": ").append(findingsJson(r.unusedStatements))
         .append(", \"unreachedBeans\": ").append(findingsJson(r.unreachedBeans))
         .append("}\n");
        return b.toString();
    }
    static String findingsJson(List<Finding> findings) {
        StringBuilder b = new StringBuilder("[");
        for (int i = 0; i < findings.size(); i++) {
            if (i > 0) b.append(", ");
            Finding f = findings.get(i);
            b.append("{\"node\": \"").append(Json.esc(f.nodeId()))
             .append("\", \"kind\": \"").append(Json.esc(f.kind()))
             .append("\", \"method\": \"").append(Json.esc(f.method()))
             .append("\", \"confidence\": \"").append(f.confidence())
             .append("\", \"reason\": \"").append(Json.esc(f.reason())).append("\"}");
        }
        return b.append(']').toString();
    }
}

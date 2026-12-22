package dev.cinnagraph;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;

/**
 * check: architecture guard rules over the graph, for CI.
 *
 *   controller-direct-mapper  a controller must not inject/call a mapper
 *                             or repository directly (go through a service)
 *   dependency-cycle          class-level dependency cycles (SCC > 1)
 *   cross-module              a class may only depend on modules reachable
 *                             from its build file's declared dependencies
 *                             (transitive closure; Maven pom / Gradle);
 *                             skipped with a note when no module build
 *                             files are found
 *
 * Each rule's severity is error (default), warn, or off, settable via
 * --rule name=severity or a properties config file. Exit code is 1 when
 * any error-severity violation exists.
 */
final class Check {
    record Violation(String rule, String severity, String message) {}
    static final class Result {
        final List<Violation> violations = new ArrayList<>();
        final List<String> notes = new ArrayList<>();
        long errors() { return violations.stream().filter(v -> v.severity().equals("error")).count(); }
        long warnings() { return violations.stream().filter(v -> v.severity().equals("warn")).count(); }
        int exitCode() { return errors() > 0 ? 1 : 0; }
    }
    static final List<String> RULES = List.of(
        "controller-direct-mapper", "dependency-cycle", "cross-module");
    static final Set<String> CLASS_KINDS = Set.of("controller", "service", "repository",
        "mapper", "component", "config", "entity", "feign", "bean", "dubbo");

    static Result run(Graph g, Path root, Map<String, String> severities) {
        Result r = new Result();
        for (String rule : RULES) {
            String sev = severities.getOrDefault(rule, "error");
            if (sev.equals("off")) { r.notes.add(rule + ": off"); continue; }
            switch (rule) {
                case "controller-direct-mapper" -> controllerDirectMapper(g, r, sev);
                case "dependency-cycle" -> dependencyCycles(g, r, sev);
                case "cross-module" -> crossModule(g, root, r, sev);
                default -> {}
            }
        }
        return r;
    }

    static void controllerDirectMapper(Graph g, Result r, String sev) {
        Set<String> seen = new TreeSet<>();
        for (Edge e : g.edges.values()) {
            if (!e.kind.equals("injects") && !e.kind.equals("calls")) continue;
            Node from = g.nodes.get(e.from), to = g.nodes.get(e.to);
            if (from == null || to == null) continue;
            if (from.kind.equals("controller")
                    && (to.kind.equals("mapper") || to.kind.equals("repository"))
                    && seen.add(e.from + "->" + e.to))
                r.violations.add(new Violation("controller-direct-mapper", sev,
                    from.label + " -> " + to.label + " (" + to.kind + ") bypasses the service layer"));
        }
    }

    static void dependencyCycles(Graph g, Result r, String sev) {
        Map<String, List<String>> adj = new HashMap<>();
        for (Node n : g.nodes.values())
            if (CLASS_KINDS.contains(n.kind)) adj.put(n.id, new ArrayList<>());
        for (Edge e : g.edges.values()) {
            if (!Set.of("injects", "calls", "defines", "dubbo-ref", "implemented-by").contains(e.kind))
                continue;
            if (e.from.equals(e.to)) continue;
            if (adj.containsKey(e.from) && adj.containsKey(e.to)
                    && !adj.get(e.from).contains(e.to))
                adj.get(e.from).add(e.to);
        }
        // Tarjan SCC, iterative to survive large graphs
        Map<String, Integer> index = new HashMap<>(), low = new HashMap<>();
        Deque<String> stack = new ArrayDeque<>();
        Set<String> onStack = new HashSet<>();
        int counter = 0;
        for (String start : new TreeSet<>(adj.keySet())) {
            if (index.containsKey(start)) continue;
            Deque<Object[]> work = new ArrayDeque<>();
            work.push(new Object[]{start, 0});
            while (!work.isEmpty()) {
                Object[] frame = work.peek();
                String v = (String) frame[0];
                int child = (Integer) frame[1];
                if (child == 0) {
                    index.put(v, counter); low.put(v, counter); counter++;
                    stack.push(v); onStack.add(v);
                }
                List<String> next = adj.getOrDefault(v, List.of());
                if (child < next.size()) {
                    frame[1] = child + 1;
                    String w = next.get(child);
                    if (!index.containsKey(w)) work.push(new Object[]{w, 0});
                    else if (onStack.contains(w))
                        low.put(v, Math.min(low.get(v), index.get(w)));
                } else {
                    work.pop();
                    if (!work.isEmpty()) {
                        String parent = (String) work.peek()[0];
                        low.put(parent, Math.min(low.get(parent), low.get(v)));
                    }
                    if (low.get(v).equals(index.get(v))) {
                        List<String> scc = new ArrayList<>();
                        String w;
                        do { w = stack.pop(); onStack.remove(w); scc.add(w); } while (!w.equals(v));
                        if (scc.size() > 1) {
                            Collections.sort(scc);
                            r.violations.add(new Violation("dependency-cycle", sev,
                                "cycle of " + scc.size() + ": " + String.join(" -> ",
                                    scc.stream().map(id -> g.nodes.get(id).label).toList())));
                        }
                    }
                }
            }
        }
    }

    // ---------- cross-module (build-file declared dependencies) ----------

    /** module dir (relative, '/'-separated) -> set of module dirs it may depend on. */
    static Map<String, Set<String>> moduleDeps(Path root) {
        Map<String, Set<String>> out = new LinkedHashMap<>();
        // Maven
        Path rootPom = root.resolve("pom.xml");
        if (Files.exists(rootPom)) {
            String pom = read(rootPom);
            List<String> modules = allGroups(pom, "<module>([^<]+)</module>");
            Map<String, String> artifactToModule = new HashMap<>();
            Map<String, List<String>> declared = new LinkedHashMap<>();
            for (String mod : modules) {
                Path mp = root.resolve(mod).resolve("pom.xml");
                if (!Files.exists(mp)) continue;
                String mpom = read(mp);
                String artifact = pomArtifactId(mpom);
                if (artifact != null) artifactToModule.put(artifact, mod);
                declared.put(mod, pomDependencies(mpom));
            }
            List<String> inherited = pomDependencies(pom);
            for (var e : declared.entrySet()) {
                Set<String> allowed = new TreeSet<>();
                for (String dep : e.getValue()) {
                    String target = artifactToModule.get(dep);
                    if (target != null && !target.equals(e.getKey())) allowed.add(target);
                }
                for (String dep : inherited) {
                    String target = artifactToModule.get(dep);
                    if (target != null && !target.equals(e.getKey())) allowed.add(target);
                }
                out.put(e.getKey(), allowed);
            }
            if (!out.isEmpty()) return out;
        }
        // Gradle
        for (String settings : List.of("settings.gradle", "settings.gradle.kts")) {
            Path sp = root.resolve(settings);
            if (!Files.exists(sp)) continue;
            String text = read(sp);
            List<String> modules = new ArrayList<>();
            Matcher m = Pattern.compile("include\\s*\\(?\\s*((?:['\"][^'\"]+['\"]\\s*,?\\s*)+)").matcher(text);
            while (m.find())
                for (String q : allGroups(m.group(1), "['\"]([^'\"]+)['\"]"))
                    modules.add(q.replaceFirst("^:", "").replace(':', '/'));
            for (String mod : modules) {
                Set<String> allowed = new TreeSet<>();
                for (String bf : List.of("build.gradle", "build.gradle.kts")) {
                    Path bp = root.resolve(mod).resolve(bf);
                    if (!Files.exists(bp)) continue;
                    for (String dep : allGroups(read(bp), "project\\s*\\(\\s*['\"]:([^'\"]+)['\"]\\s*\\)"))
                        allowed.add(dep.replace(':', '/'));
                }
                out.put(mod, allowed);
            }
            if (!out.isEmpty()) return out;
        }
        return out;
    }

    static String pomArtifactId(String pom) {
        String noParent = pom.replaceAll("(?s)<parent>.*?</parent>", " ");
        Matcher m = Pattern.compile("<artifactId>([^<]+)</artifactId>").matcher(noParent);
        return m.find() ? m.group(1).trim() : null;
    }
    /** artifactIds inside <dependencies> (not dependencyManagement). */
    static List<String> pomDependencies(String pom) {
        String noDm = pom.replaceAll("(?s)<dependencyManagement>.*?</dependencyManagement>", " ");
        List<String> out = new ArrayList<>();
        Matcher blocks = Pattern.compile("(?s)<dependencies>(.*?)</dependencies>").matcher(noDm);
        while (blocks.find())
            out.addAll(allGroups(blocks.group(1), "<artifactId>([^<]+)</artifactId>"));
        return out;
    }
    static List<String> allGroups(String text, String regex) {
        List<String> out = new ArrayList<>();
        Matcher m = Pattern.compile(regex).matcher(text);
        while (m.find()) out.add(m.group(1).trim());
        return out;
    }
    static String read(Path p) {
        try { return Files.readString(p); } catch (IOException e) { return ""; }
    }

    static void crossModule(Graph g, Path root, Result r, String sev) {
        Map<String, Set<String>> deps = moduleDeps(root);
        if (deps.isEmpty()) {
            r.notes.add("cross-module: skipped (no Maven/Gradle module build files found)");
            return;
        }
        // build tools resolve dependencies transitively: allow the closure
        Map<String, Set<String>> allowed = new HashMap<>();
        for (String mod : deps.keySet()) {
            Set<String> closure = new TreeSet<>();
            Deque<String> dq = new ArrayDeque<>(deps.getOrDefault(mod, Set.of()));
            while (!dq.isEmpty()) {
                String cur = dq.poll();
                if (closure.add(cur)) dq.addAll(deps.getOrDefault(cur, Set.of()));
            }
            closure.remove(mod);
            allowed.put(mod, closure);
        }
        List<String> modules = new ArrayList<>(deps.keySet());
        modules.sort(Comparator.comparingInt(String::length).reversed());
        Map<String, String> nodeModule = new HashMap<>();
        for (Node n : g.nodes.values()) {
            String file = n.attrs.get("file");
            if (file == null) continue;
            String rel = file.replace('\\', '/');
            for (String mod : modules)
                if (rel.startsWith(mod + "/")) { nodeModule.put(n.id, mod); break; }
        }
        // aggregate per module pair: count + one example
        Map<String, Integer> counts = new TreeMap<>();
        Map<String, String> examples = new HashMap<>();
        Set<String> seenPair = new HashSet<>();
        for (Edge e : g.edges.values()) {
            if (!Set.of("injects", "calls", "defines", "dubbo-ref").contains(e.kind)) continue;
            String fromMod = nodeModule.get(e.from), toMod = nodeModule.get(e.to);
            if (fromMod == null || toMod == null || fromMod.equals(toMod)) continue;
            if (allowed.getOrDefault(fromMod, Set.of()).contains(toMod)) continue;
            String pair = fromMod + " -> " + toMod;
            if (seenPair.add(pair + "|" + e.from + "->" + e.to)) {
                counts.merge(pair, 1, Integer::sum);
                examples.putIfAbsent(pair,
                    g.nodes.get(e.from).label + " -> " + g.nodes.get(e.to).label);
            }
        }
        counts.forEach((pair, count) -> r.violations.add(new Violation("cross-module", sev,
            pair + ": " + count + " class dependencies not declared in the build file (e.g. "
                + examples.get(pair) + ")")));
    }

    // ---------- config + rendering ----------

    /** Properties file: rule-name=error|warn|off per line, # comments. */
    static Map<String, String> loadConfig(Path file) throws IOException {
        Map<String, String> out = new LinkedHashMap<>();
        for (String line : Files.readAllLines(file)) {
            line = line.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            int eq = line.indexOf('=');
            if (eq > 0) out.put(line.substring(0, eq).trim(), line.substring(eq + 1).trim());
        }
        return out;
    }
    static boolean validSeverity(String s) {
        return Set.of("error", "warn", "off").contains(s);
    }

    static String renderText(Result r) {
        StringBuilder b = new StringBuilder();
        for (String note : r.notes) b.append("note: ").append(note).append('\n');
        for (Violation v : r.violations)
            b.append(v.severity().toUpperCase(Locale.ROOT)).append(" [").append(v.rule())
             .append("] ").append(v.message()).append('\n');
        b.append("check: ").append(r.errors()).append(" error(s), ")
         .append(r.warnings()).append(" warning(s)\n");
        return b.toString();
    }
    static String renderJson(Result r) {
        StringBuilder b = new StringBuilder("{\"violations\": [");
        for (int i = 0; i < r.violations.size(); i++) {
            Violation v = r.violations.get(i);
            if (i > 0) b.append(", ");
            b.append("{\"rule\": \"").append(v.rule()).append("\", \"severity\": \"")
             .append(v.severity()).append("\", \"message\": \"").append(Json.esc(v.message()))
             .append("\"}");
        }
        b.append("], \"notes\": ").append(DiffImpact.jsonList(r.notes))
         .append(", \"errors\": ").append(r.errors())
         .append(", \"warnings\": ").append(r.warnings()).append("}\n");
        return b.toString();
    }
}

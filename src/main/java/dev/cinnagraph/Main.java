package dev.cinnagraph;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;

/**
 * Cinnagraph — drawn in cinnabar, clear at a glance. See how a Spring
 * project actually runs:
 * endpoint -> controller -> service -> mapper -> table / topic / feign.
 *
 *   cinnagraph scan   <projectDir> [--out <dir>] [--exclude <dir>]...
 *                     [--format mermaid [--focus <symbol>] [--depth <n>] [--max-nodes <n>]]
 *                     [--format openapi]
 *                     [--watch [--debounce-ms <n>] [--max-rescans <n>]]
 *   cinnagraph impact <projectDir> <symbolOrTable|Class#method[/arity]> [--exclude <dir>]...
 *   cinnagraph trace  <projectDir> <endpointSubstring> [--format text|mermaid-sequence]
 *                     [--exclude <dir>]...
 *   cinnagraph diff-impact <projectDir> [--base <ref> | --staged]
 *                     [--format text|markdown|json] [--exclude <dir>]...
 *                     (no --base/--staged: unified diff is read from stdin)
 *   cinnagraph check  <projectDir> [--rule <name>=error|warn|off]...
 *                     [--config <file>] [--format text|json] [--exclude <dir>]...
 *   cinnagraph graph-diff <oldGraphJson> <newGraphJson>
 *                     [--format text|markdown|json] [--fail-on-change]
 *   cinnagraph dead-code <projectDir> [--format text|markdown|json] [--exclude <dir>]...
 *   cinnagraph security-scan <projectDir> [--format text|markdown|json] [--exclude <dir>]...
 *   cinnagraph hotspots <projectDir> [--top <n>] [--format text|markdown|json] [--exclude <dir>]...
 *   cinnagraph tx-report <projectDir> [--format text|markdown|json] [--exclude <dir>]...
 *   cinnagraph scan   <projectDir> --profile <name>          (what wires up)
 *   cinnagraph scan   <projectDir> --profile <a>,<b>         (node diff a vs b)
 *   cinnagraph mcp    <projectDir> [--exclude <dir>]...   (stdio MCP server)
 *
 * Runtime layer (off by default): run the app once with
 *   java -javaagent:cinnagraph.jar=out=runtime.json -jar your-app.jar
 * then pass --runtime runtime.json to scan/trace/impact to merge the
 * runtime facts into the static graph (runtime wins conflicts; see
 * RuntimeMerge for the fixed rules).
 *
 * Trace is method-scoped: from an endpoint it follows only the handler
 * method's actual call chain (including intra-class calls), so table
 * reads/writes of sibling methods are not expanded. Impact with
 * Class#method is likewise method-scoped in reverse; append /arity
 * (Class#method/2) to pick one overload. A plain class or table query
 * keeps the class-level behaviour. Method identity on edges is
 * name/arity throughout.
 */
public final class Main {
    public static void main(String[] args) throws Exception {
        System.exit(run(args));
    }
    static int run(String[] args) throws Exception {
        if (args.length == 0) { usage(); return 2; }
        switch (args[0]) {
            case "--version", "version" -> { System.out.println("cinnagraph 1.0.0"); return 0; }
            case "graph-diff" -> {
                if (args.length < 3) {
                    System.err.println("usage: cinnagraph graph-diff <oldGraphJson> <newGraphJson>");
                    return 2;
                }
                for (int i = 1; i <= 2; i++)
                    if (!Files.isRegularFile(Path.of(args[i]))) {
                        System.err.println("not a file: " + args[i]);
                        return 2;
                    }
            }
            case "scan", "impact", "trace", "diff-impact", "check", "dead-code",
                 "security-scan", "hotspots", "tx-report", "mcp" -> {
                int need = args[0].equals("impact") || args[0].equals("trace") ? 3 : 2;
                if (args.length < need) {
                    System.err.println("missing argument for " + args[0]);
                    usage();
                    return 2;
                }
                Path root = Path.of(args[1]);
                if (!Files.isDirectory(root)) {
                    System.err.println("not a directory: " + args[1]);
                    return 2;
                }
            }
            default -> { usage(); return 2; }
        }
        try {
        switch (args[0]) {
            case "scan" -> { return scan(args); }
            case "impact" -> System.out.print(impact(load(args), args[2]));
            case "trace" -> System.out.print("mermaid-sequence".equals(opt(args, "--format"))
                ? traceSequence(load(args), args[2]) : trace(load(args), args[2]));
            case "diff-impact" -> { return diffImpact(args); }
            case "check" -> { return check(args); }
            case "graph-diff" -> { return graphDiff(args); }
            case "dead-code" -> {
                DeadCode.Result r = DeadCode.analyze(load(args));
                System.out.print(switch (opt(args, "--format") == null ? "text" : opt(args, "--format")) {
                    case "markdown", "md" -> DeadCode.renderMarkdown(r);
                    case "json" -> DeadCode.renderJson(r);
                    default -> DeadCode.renderText(r);
                });
            }
            case "security-scan" -> {
                SecurityScan.Result r = SecurityScan.analyze(
                    load(args), Path.of(args[1]), excludes(args));
                System.out.print(switch (opt(args, "--format") == null ? "text" : opt(args, "--format")) {
                    case "markdown", "md" -> SecurityScan.renderMarkdown(r);
                    case "json" -> SecurityScan.renderJson(r);
                    default -> SecurityScan.renderText(r);
                });
            }
            case "hotspots" -> {
                int top = Math.max(1, optInt(args, "--top", 10));
                Reports.Hotspots h = Reports.hotspots(load(args), top);
                System.out.print(switch (opt(args, "--format") == null ? "text" : opt(args, "--format")) {
                    case "markdown", "md" -> Reports.hotspotsMarkdown(h, top);
                    case "json" -> Reports.hotspotsJson(h);
                    default -> Reports.hotspotsText(h, top);
                });
            }
            case "tx-report" -> {
                Reports.TxResult r = Reports.txReport(load(args));
                System.out.print(switch (opt(args, "--format") == null ? "text" : opt(args, "--format")) {
                    case "markdown", "md" -> Reports.txMarkdown(r);
                    case "json" -> Reports.txJson(r);
                    default -> Reports.txText(r);
                });
            }
            case "mcp" -> mcp(load(args));
            default -> { return 2; }
        }
        } catch (IOException e) {
            System.err.println("error: " + e.getMessage());
            return 2;
        }
        return 0;
    }
    static void usage() {
        System.out.println("usage: cinnagraph scan <projectDir> [--out <dir>] [--format mermaid|openapi] [--watch]"
            + " | impact <projectDir> <symbol|Class#method[/arity]>"
            + " | trace <projectDir> <endpoint> [--format mermaid-sequence]"
            + " | diff-impact <projectDir> [--base <ref>] [--format text|markdown|json]"
            + " | check <projectDir> [--rule <name>=error|warn|off]"
            + " | graph-diff <old.json> <new.json> [--format markdown] [--fail-on-change]"
            + " | dead-code <projectDir> [--format markdown|json]"
            + " | security-scan <projectDir> [--format markdown|json]"
            + " | hotspots <projectDir> [--top <n>] [--format markdown|json]"
            + " | tx-report <projectDir> [--format markdown|json]"
            + " | scan <projectDir> --profile <a>[,<b>]"
            + " | mcp <projectDir>   (project commands accept [--exclude <dir>]..."
            + " [--runtime <runtime.json>])");
    }
    static Set<String> excludes(String[] args) {
        Set<String> out = new LinkedHashSet<>();
        for (int i = 2; i < args.length; i++) {
            if (args[i].equals("--exclude") && i + 1 < args.length) addExcludes(out, args[++i]);
            else if (args[i].startsWith("--exclude=")) addExcludes(out, args[i].substring(10));
        }
        return out;
    }
    static void addExcludes(Set<String> out, String v) {
        for (String part : v.split(",")) if (!part.isBlank()) out.add(part.trim());
    }
    static Graph load(String[] args) throws IOException {
        Graph g = new Scanner().scan(Path.of(args[1]), excludes(args));
        String runtime = opt(args, "--runtime");
        if (runtime != null) {
            long maxAge = optInt(args, "--runtime-max-age-hours",
                (int) RuntimeMerge.DEFAULT_MAX_AGE_HOURS);
            RuntimeMerge.merge(g, Path.of(runtime), maxAge);
        }
        return g;
    }
    static Graph load(String dir) throws IOException {
        return new Scanner().scan(Path.of(dir));
    }
    static String opt(String[] args, String name) {
        for (int i = 2; i < args.length; i++) {
            if (args[i].equals(name) && i + 1 < args.length) return args[i + 1];
            if (args[i].startsWith(name + "=")) return args[i].substring(name.length() + 1);
        }
        return null;
    }
    static boolean flag(String[] args, String name) {
        for (String a : args) if (a.equals(name)) return true;
        return false;
    }
    static int optInt(String[] args, String name, int dflt) {
        String v = opt(args, name);
        if (v == null) return dflt;
        try { return Integer.parseInt(v); } catch (NumberFormatException e) { return dflt; }
    }

    static int scan(String[] args) throws Exception {
        Path root = Path.of(args[1]);
        String profile = opt(args, "--profile");
        if (profile != null) {
            if (flag(args, "--watch") || opt(args, "--format") != null) {
                System.err.println("--profile prints a profile view; "
                    + "it cannot combine with --watch/--format");
                return 2;
            }
            Graph g = load(args);
            String[] parts = profile.split(",");
            if (parts.length == 1) {
                System.out.print(Profiles.renderView(g, Profiles.view(g, parts[0].trim())));
                return 0;
            }
            if (parts.length == 2) {
                System.out.print(Profiles.renderDiff(g,
                    Profiles.diff(g, parts[0].trim(), parts[1].trim())));
                return 0;
            }
            System.err.println("--profile takes <name> or <a>,<b>");
            return 2;
        }
        if (flag(args, "--watch")) {
            if (opt(args, "--runtime") != null) {
                System.err.println("--watch rescans statically; it cannot combine with --runtime");
                return 2;
            }
            if (opt(args, "--format") != null) {
                System.err.println("--watch writes graph.json/graph.html; "
                    + "it cannot combine with --format");
                return 2;
            }
            Path out = opt(args, "--out") == null ? root : Path.of(opt(args, "--out"));
            try {
                Watch.watch(root, out, excludes(args),
                    Math.max(0, optInt(args, "--debounce-ms", 300)),
                    optInt(args, "--max-rescans", 0), System.out);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return 0;
        }
        Graph g = load(args);
        if ("openapi".equals(opt(args, "--format"))) {
            String title = root.getFileName() == null ? "project" : root.getFileName().toString();
            String doc = OpenApi.render(g, title);
            String outOpt = opt(args, "--out");
            if (outOpt == null) { System.out.print(doc); return 0; }
            Path out = Path.of(outOpt);
            Files.createDirectories(out);
            Files.writeString(out.resolve("openapi.json"), doc);
            System.out.println("wrote " + out.resolve("openapi.json"));
            return 0;
        }
        if ("mermaid".equals(opt(args, "--format"))) {
            String mmd = Mermaid.render(g, opt(args, "--focus"),
                optInt(args, "--depth", 2), optInt(args, "--max-nodes", 80));
            String outOpt = opt(args, "--out");
            if (outOpt == null) { System.out.print(mmd); return 0; }
            Path out = Path.of(outOpt);
            Files.createDirectories(out);
            Files.writeString(out.resolve("graph.mmd"), mmd);
            System.out.println("wrote " + out.resolve("graph.mmd"));
            return 0;
        }
        Path out = opt(args, "--out") == null ? root : Path.of(opt(args, "--out"));
        writeGraph(root, out, excludes(args), System.out, g);
        if (g.mergeReport != null) System.out.print(RuntimeMerge.renderReport(g.mergeReport));
        return 0;
    }

    /** Scan (or reuse g) and write graph.json + graph.html into out. */
    static void writeGraph(Path root, Path out, Set<String> excludes,
                           java.io.PrintStream log) throws IOException {
        writeGraph(root, out, excludes, log, new Scanner().scan(root, excludes));
    }
    static void writeGraph(Path root, Path out, Set<String> excludes,
                           java.io.PrintStream log, Graph g) throws IOException {
        Files.createDirectories(out);
        Files.writeString(out.resolve("graph.json"), Json.graph(g, root.toString()));
        String title = root.getFileName() == null ? "project" : root.getFileName().toString();
        Files.writeString(out.resolve("graph.html"), Html.render(g, title));
        log.printf("scanned %s: %d nodes, %d edges, %d warnings (%d files, %d ms)%n",
            root, g.nodes.size(), g.edges.size(), g.warnings.size(), g.filesScanned, g.scanMillis);
        g.warnings.forEach(w -> log.println("  warning: " + w));
        log.println("wrote " + out.resolve("graph.json") + " and " + out.resolve("graph.html"));
    }

    static List<Node> match(Graph g, String query) {
        String q = query.toLowerCase(Locale.ROOT);
        List<Node> exact = g.nodes.values().stream()
            .filter(n -> n.id.equalsIgnoreCase(query) || n.label.equalsIgnoreCase(query)
                || n.id.equalsIgnoreCase("table:" + query) || n.id.equalsIgnoreCase("topic:" + query))
            .toList();
        if (!exact.isEmpty()) return exact;
        return g.nodes.values().stream()
            .filter(n -> n.id.toLowerCase(Locale.ROOT).contains(q)
                || n.label.toLowerCase(Locale.ROOT).contains(q)).toList();
    }

    /** Reverse reachability: who is affected if this symbol/table/topic changes.
     *  Class#method narrows to callers of that method (transitively, method-scoped). */
    static String impact(Graph g, String query) {
        int hash = query.lastIndexOf('#');
        if (hash > 0 && hash < query.length() - 1)
            return impactMethod(g, query.substring(0, hash), query.substring(hash + 1), query);
        List<Node> seeds = match(g, query);
        if (seeds.isEmpty()) return "no node matches: " + query + "\n";
        Set<String> seen = new LinkedHashSet<>();
        Deque<String> dq = new ArrayDeque<>();
        seeds.forEach(n -> { seen.add(n.id); dq.add(n.id); });
        while (!dq.isEmpty()) {
            String cur = dq.poll();
            for (Edge e : g.in(cur)) if (seen.add(e.from)) dq.add(e.from);
        }
        return reportImpact(query, seen, g);
    }

    static String reportImpact(String query, Set<String> seen, Graph g) {
        return reportStates(query, seen, g);
    }

    /** Does a method query ("name" or "name/arity") match a concrete method key?
     *  A name-only query matches every overload; a name/arity query also matches
     *  a name-only key (e.g. an XML statement whose Java arity is unknown). */
    static boolean methodMatches(String query, String key) {
        if (query == null || key == null) return false;
        if (query.equals(key)) return true;
        String qName = query.contains("/") ? query.substring(0, query.indexOf('/')) : query;
        String kName = key.contains("/") ? key.substring(0, key.indexOf('/')) : key;
        if (!qName.equals(kName)) return false;
        return !query.contains("/") || !key.contains("/");
    }
    static String methodName(String key) {
        return key == null ? null : key.contains("/") ? key.substring(0, key.indexOf('/')) : key;
    }

    /** Method-scoped reverse reachability for a Class#method[/arity] query. */
    static String impactMethod(Graph g, String classQuery, String method, String query) {
        List<String[]> seeds = new ArrayList<>();
        for (Node n : match(g, classQuery)) {
            Set<String> variants = new TreeSet<>();
            g.declaredMethods.getOrDefault(n.id, Set.of()).stream()
                .filter(d -> methodMatches(method, d)).forEach(variants::add);
            g.in(n.id).stream().map(e -> e.toMethod)
                .filter(d -> methodMatches(method, d)).forEach(variants::add);
            g.out(n.id).stream().map(e -> e.fromMethod)
                .filter(d -> methodMatches(method, d)).forEach(variants::add);
            if (variants.isEmpty()) continue;
            // a name-only query expands to each concrete overload; keep the
            // name-only variant only when no concrete key exists
            boolean concrete = variants.stream().anyMatch(v -> v.contains("/"));
            for (String v : variants)
                if (!concrete || v.contains("/")) seeds.add(new String[]{n.id, v});
        }
        if (seeds.isEmpty()) return "no node matches: " + query + "\n";
        return reportStates(query, reverseMethod(g, seeds), g);
    }

    /** Method-scoped reverse reachability from seed states [nodeId, methodOrNull].
     *  Returns states "id" (class-level) or "id#method". */
    static Set<String> reverseMethod(Graph g, List<String[]> seedStates) {
        Set<String> seen = new LinkedHashSet<>();
        Deque<String[]> dq = new ArrayDeque<>();
        for (String[] seed : seedStates) {
            String key = seed[1] == null ? seed[0] : seed[0] + "\u0000" + seed[1];
            if (seen.add(key)) dq.add(seed);
        }
        while (!dq.isEmpty()) {
            String[] cur = dq.poll();
            String id = cur[0], scope = cur[1];
            if (scope != null)
                g.selfCalls.getOrDefault(id, Map.of()).forEach((caller, callees) -> {
                    if (callees.stream().anyMatch(c -> methodMatches(scope, c))
                            && seen.add(id + "\u0000" + caller))
                        dq.add(new String[]{id, caller});
                });
            for (Edge e : g.in(id)) {
                if (scope == null) {
                    if (seen.add(e.from)) dq.add(new String[]{e.from, null});
                } else if (methodMatches(scope, e.toMethod)) {
                    String key = e.fromMethod == null ? e.from : e.from + "\u0000" + e.fromMethod;
                    if (seen.add(key)) dq.add(new String[]{e.from, e.fromMethod});
                } else if (e.kind.equals("implemented-by")) {
                    if (seen.add(e.from + "\u0000" + scope)) dq.add(new String[]{e.from, scope});
                }
            }
        }
        return seen;
    }

    static String reportStates(String query, Set<String> seen, Graph g) {
        StringBuilder b = new StringBuilder();
        b.append("impact of ").append(query).append(" — ").append(seen.size()).append(" affected nodes\n");
        Map<String, List<String>> byKind = new TreeMap<>();
        for (String state : seen) {
            int h = state.indexOf('\u0000');
            String id = h > 0 ? state.substring(0, h) : state;
            Node n = g.nodes.get(id);
            if (n == null) continue;
            String display = h > 0 ? n.label + "#" + state.substring(h + 1) : n.label;
            byKind.computeIfAbsent(n.kind, k -> new ArrayList<>()).add(display + "  (" + state.replace('\u0000', '#') + ")");
        }
        byKind.forEach((kind, list) -> {
            b.append(kind).append(":\n");
            list.stream().sorted().forEach(x -> b.append("  ").append(x).append('\n'));
        });
        return b.toString();
    }

    /** One trace step. display is the text-mode target rendering. */
    record TraceEvent(int depth, String from, String to, String kind, String label,
                      String display, boolean seen) {}

    static List<Node> traceSeeds(Graph g, String query) {
        List<Node> seeds = match(g, query).stream()
            .filter(n -> n.kind.equals("endpoint") || n.kind.equals("scheduled") || n.kind.equals("topic"))
            .toList();
        return seeds.isEmpty() ? match(g, query) : seeds;
    }

    /** Forward chain from an endpoint (or any node), method-scoped where the
     *  entry edge names a handler/listener method. Iterative: a call chain
     *  thousands of classes deep must not overflow the stack. */
    static List<TraceEvent> traceEvents(Graph g, Node seed) {
        List<TraceEvent> events = new ArrayList<>();
        Set<String> expanded = new HashSet<>();
        expanded.add(seed.id + "#null");
        // frame: [id, scope, depth, nextActionIndex]
        Deque<Object[]> stack = new ArrayDeque<>();
        stack.push(new Object[]{seed.id, null, 1, 0});
        while (!stack.isEmpty()) {
            Object[] frame = stack.peek();
            String id = (String) frame[0], scope = (String) frame[1];
            int depth = (Integer) frame[2], idx = (Integer) frame[3];
            List<String> callees = scope == null ? List.of()
                : new ArrayList<>(new TreeSet<>(
                    g.selfCalls.getOrDefault(id, Map.of()).getOrDefault(scope, Set.of())));
            List<Edge> edges = new ArrayList<>(g.out(id));
            // aspects intercept this node: show them in the chain even though
            // the intercepts edge points aspect -> target
            for (Edge in : g.in(id))
                if (in.kind.equals("intercepts")
                        && (scope == null || in.toMethod == null
                            || methodMatches(scope, in.toMethod)))
                    edges.add(new Edge(id, in.from, "intercepted-by", in.label,
                        scope, in.fromMethod));
            if (idx >= callees.size() + edges.size()) { stack.pop(); continue; }
            frame[3] = idx + 1;
            if (idx < callees.size()) {
                String callee = callees.get(idx);
                boolean seen = expanded.contains(id + "#" + callee);
                Node self = g.nodes.get(id);
                events.add(new TraceEvent(depth, id, id, "self-call",
                    "self-call: " + methodName(scope) + " -> " + methodName(callee),
                    (self == null ? id : self.kind + " " + self.label + "#" + methodName(callee)), seen));
                if (!seen) {
                    expanded.add(id + "#" + callee);
                    stack.push(new Object[]{id, callee, depth + 1, 0});
                }
                continue;
            }
            Edge e = edges.get(idx - callees.size());
            if (scope != null && !methodMatches(scope, e.fromMethod)
                    && !(e.fromMethod == null && e.kind.equals("implemented-by"))) continue;
            String nextScope = e.toMethod != null ? e.toMethod
                : (e.kind.equals("implemented-by") ? scope : null);
            Node to = g.nodes.get(e.to);
            boolean seen = expanded.contains(e.to + "#" + nextScope);
            events.add(new TraceEvent(depth, id, e.to, e.kind, e.kind + ": " + e.label,
                to == null ? e.to : to.kind + " " + to.label, seen));
            if (!seen) {
                expanded.add(e.to + "#" + nextScope);
                stack.push(new Object[]{e.to, nextScope, depth + 1, 0});
            }
        }
        return events;
    }

    static String trace(Graph g, String query) {
        List<Node> seeds = traceSeeds(g, query);
        if (seeds.isEmpty()) return "no node matches: " + query + "\n";
        StringBuilder b = new StringBuilder();
        for (Node seed : seeds) {
            b.append("trace ").append(seed.id).append('\n');
            for (TraceEvent ev : traceEvents(g, seed))
                b.append("  ".repeat(ev.depth())).append("-[").append(ev.label())
                 .append("]-> ").append(ev.display())
                 .append(ev.seen() ? " (seen)" : "").append('\n');
        }
        return b.toString();
    }

    /** Mermaid sequenceDiagram for the same method-scoped chain. */
    static String traceSequence(Graph g, String query) {
        List<Node> seeds = traceSeeds(g, query);
        if (seeds.isEmpty()) return "%% no node matches: " + query + "\nsequenceDiagram\n";
        StringBuilder b = new StringBuilder("sequenceDiagram\n");
        for (Node seed : seeds) {
            List<TraceEvent> events = traceEvents(g, seed);
            Map<String, String> alias = new LinkedHashMap<>();
            alias.put(seed.id, "p0");
            for (TraceEvent ev : events) {
                alias.putIfAbsent(ev.from(), "p" + alias.size());
                alias.putIfAbsent(ev.to(), "p" + alias.size());
            }
            if (seeds.size() > 1) b.append("  %% trace ").append(seed.id).append('\n');
            alias.forEach((id, a) -> {
                Node n = g.nodes.get(id);
                String label = n == null ? id : n.kind + " " + n.label;
                b.append("  participant ").append(a).append(" as ")
                 .append(label.replaceAll("[\\r\\n;]", " ")).append('\n');
            });
            for (TraceEvent ev : events)
                b.append("  ").append(alias.get(ev.from())).append("->>")
                 .append(alias.get(ev.to())).append(": ")
                 .append(ev.label().replaceAll("[\\r\\n;]", " "))
                 .append(ev.seen() ? " (seen)" : "").append('\n');
        }
        return b.toString();
    }

    static int diffImpact(String[] args) throws Exception {
        Path root = Path.of(args[1]);
        String patch;
        String base = opt(args, "--base");
        if (base != null) patch = gitDiff(root, "diff", "--unified=0", "--no-color", base);
        else if (flag(args, "--staged"))
            patch = gitDiff(root, "diff", "--cached", "--unified=0", "--no-color");
        else patch = new String(System.in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        if (patch == null) return 2; // git error already reported
        Graph g = load(args);
        DiffImpact.Result r = DiffImpact.analyze(g, root, DiffImpact.parsePatch(patch), excludes(args));
        String format = opt(args, "--format");
        System.out.print(switch (format == null ? "text" : format) {
            case "markdown", "md" -> DiffImpact.renderMarkdown(r);
            case "json" -> DiffImpact.renderJson(r);
            default -> DiffImpact.renderText(r);
        });
        return 0;
    }
    static String gitDiff(Path root, String... gitArgs) throws Exception {
        List<String> cmd = new ArrayList<>(List.of("git", "-C", root.toString()));
        cmd.addAll(List.of(gitArgs));
        Process proc = new ProcessBuilder(cmd).redirectErrorStream(false).start();
        String out = new String(proc.getInputStream().readAllBytes(),
            java.nio.charset.StandardCharsets.UTF_8);
        String err = new String(proc.getErrorStream().readAllBytes(),
            java.nio.charset.StandardCharsets.UTF_8);
        if (proc.waitFor() != 0) {
            System.err.println("git diff failed: " + err.trim());
            return null;
        }
        return out;
    }

    static int graphDiff(String[] args) throws Exception {
        GraphDiff.Result r;
        try {
            r = GraphDiff.diff(GraphDiff.load(Path.of(args[1])), GraphDiff.load(Path.of(args[2])));
        } catch (IOException e) {
            System.err.println("graph-diff: " + e.getMessage());
            return 2;
        }
        String format = opt(args, "--format");
        System.out.print(switch (format == null ? "text" : format) {
            case "markdown", "md" -> GraphDiff.renderMarkdown(r, args[1], args[2]);
            case "json" -> GraphDiff.renderJson(r);
            default -> GraphDiff.renderText(r, args[1], args[2]);
        });
        return flag(args, "--fail-on-change") && !r.empty() ? 1 : 0;
    }

    static int check(String[] args) throws Exception {
        Path root = Path.of(args[1]);
        Map<String, String> severities = new LinkedHashMap<>();
        String config = opt(args, "--config");
        if (config != null) severities.putAll(Check.loadConfig(Path.of(config)));
        for (int i = 2; i < args.length; i++) {
            String v = null;
            if (args[i].equals("--rule") && i + 1 < args.length) v = args[++i];
            else if (args[i].startsWith("--rule=")) v = args[i].substring(7);
            if (v == null) continue;
            int eq = v.indexOf('=');
            if (eq <= 0 || !Check.RULES.contains(v.substring(0, eq))
                    || !Check.validSeverity(v.substring(eq + 1))) {
                System.err.println("invalid --rule: " + v + " (rules: " + Check.RULES
                    + "; severity: error|warn|off)");
                return 2;
            }
            severities.put(v.substring(0, eq), v.substring(eq + 1));
        }
        for (var e : severities.entrySet())
            if (!Check.RULES.contains(e.getKey()) || !Check.validSeverity(e.getValue())) {
                System.err.println("invalid rule config: " + e.getKey() + "=" + e.getValue());
                return 2;
            }
        Check.Result r = Check.run(load(args), root, severities);
        System.out.print("json".equals(opt(args, "--format"))
            ? Check.renderJson(r) : Check.renderText(r));
        return r.exitCode();
    }

    // ---------- MCP tool implementations ----------

    static String listEndpoints(Graph g) {
        List<Node> eps = g.nodes.values().stream()
            .filter(n -> n.kind.equals("endpoint"))
            .sorted(Comparator.comparing(n -> n.id)).toList();
        StringBuilder b = new StringBuilder(eps.size() + " endpoints\n");
        eps.forEach(n -> b.append(n.id)
            .append(n.attrs.containsKey("handler") ? "  (" + n.attrs.get("handler") + ")" : "")
            .append('\n'));
        return b.toString();
    }

    /** Endpoints/services that write (or read) a table: reverse reachability
     *  seeded only from mappers with a writes/reads edge to the table. */
    static String tableAccess(Graph g, String table, boolean write) {
        List<Node> tables = match(g, table).stream().filter(n -> n.kind.equals("table")).toList();
        if (tables.isEmpty()) return "no table matches: " + table + "\n";
        String kind = write ? "writes" : "reads";
        List<String[]> seeds = new ArrayList<>();
        for (Node t : tables)
            for (Edge e : g.in(t.id))
                if (e.kind.equals(kind)) seeds.add(new String[]{e.from, e.fromMethod});
        if (seeds.isEmpty()) {
            // no statement-level edges (e.g. MyBatis-Plus BaseMapper): fall back to maps-to
            for (Node t : tables)
                for (Edge e : g.in(t.id))
                    if (e.kind.equals("maps-to")) seeds.add(new String[]{e.from, null});
        }
        Set<String> seen = reverseMethod(g, seeds);
        tables.forEach(t -> seen.add(t.id));
        return reportStates((write ? "writers of " : "readers of ") + table, seen, g);
    }

    static String graphStats(Graph g) {
        Map<String, Long> nodeKinds = new TreeMap<>(), edgeKinds = new TreeMap<>();
        g.nodes.values().forEach(n -> nodeKinds.merge(n.kind, 1L, Long::sum));
        g.edges.values().forEach(e -> edgeKinds.merge(e.kind, 1L, Long::sum));
        StringBuilder b = new StringBuilder();
        b.append("nodes: ").append(g.nodes.size()).append("  edges: ").append(g.edges.size())
         .append("  warnings: ").append(g.warnings.size())
         .append("  files: ").append(g.filesScanned)
         .append("  scanMillis: ").append(g.scanMillis).append('\n');
        b.append("node kinds: ").append(nodeKinds).append('\n');
        b.append("edge kinds: ").append(edgeKinds).append('\n');
        return b.toString();
    }

    // ---------- minimal stdio MCP server (JSON-RPC, line-delimited) ----------

    static void mcp(Graph g) throws IOException {
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in));
        String line;
        while ((line = in.readLine()) != null) {
            if (line.isBlank()) continue;
            String id = firstMatch(line, "\"id\"\\s*:\\s*(\\d+|\"[^\"]*\")");
            String method = firstMatch(line, "\"method\"\\s*:\\s*\"([^\"]+)\"");
            if (method == null) continue;
            String result = switch (method) {
                case "initialize" -> "{\"protocolVersion\":\"2025-06-18\",\"capabilities\":{\"tools\":{}},"
                    + "\"serverInfo\":{\"name\":\"cinnagraph\",\"version\":\"1.0.0\"}}";
                case "tools/list" -> "{\"tools\":["
                    + tool("impact_of_change",
                        "Who is affected if this class, table or topic changes. "
                        + "Pass Class#method for method-scoped impact, Class#method/arity "
                        + "to pick one overload.",
                        "symbol") + ","
                    + tool("trace_endpoint",
                        "Method-scoped runtime chain from an endpoint: handler -> services -> "
                        + "mapper table reads/writes, topics, feign/dubbo clients actually called.",
                        "endpoint") + ","
                    + tool("find_table_writers",
                        "Endpoints and services that WRITE a table (seeded from writes edges only).",
                        "table") + ","
                    + tool("find_table_readers",
                        "Endpoints and services that READ a table (seeded from reads edges only).",
                        "table") + ","
                    + toolNoArg("list_endpoints",
                        "All HTTP endpoints with their handler class#method.") + ","
                    + toolNoArg("graph_stats",
                        "Node/edge counts by kind, warnings, files scanned and scan time.")
                    + "]}";
                case "tools/call" -> {
                    String name = firstMatch(line, "\"name\"\\s*:\\s*\"([^\"]+)\"");
                    String arg = firstMatch(line, "\"(?:symbol|endpoint|table)\"\\s*:\\s*\"([^\"]+)\"");
                    String text = switch (name == null ? "" : name) {
                        case "impact_of_change" -> arg == null ? "missing argument: symbol" : impact(g, arg);
                        case "trace_endpoint" -> arg == null ? "missing argument: endpoint" : trace(g, arg);
                        case "find_table_writers" -> arg == null ? "missing argument: table" : tableAccess(g, arg, true);
                        case "find_table_readers" -> arg == null ? "missing argument: table" : tableAccess(g, arg, false);
                        case "list_endpoints" -> listEndpoints(g);
                        case "graph_stats" -> graphStats(g);
                        default -> "unknown tool: " + name;
                    };
                    yield "{\"content\":[{\"type\":\"text\",\"text\":\"" + Json.esc(text) + "\"}]}";
                }
                default -> null;
            };
            if (result != null && id != null)
                System.out.println("{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"result\":" + result + "}");
            System.out.flush();
        }
    }
    static String tool(String name, String desc, String arg) {
        return "{\"name\":\"" + name + "\",\"description\":\"" + Json.esc(desc) + "\",\"inputSchema\":"
            + "{\"type\":\"object\",\"properties\":{\"" + arg + "\":{\"type\":\"string\"}},"
            + "\"required\":[\"" + arg + "\"]}}";
    }
    static String toolNoArg(String name, String desc) {
        return "{\"name\":\"" + name + "\",\"description\":\"" + Json.esc(desc) + "\",\"inputSchema\":"
            + "{\"type\":\"object\",\"properties\":{},\"required\":[]}}";
    }
    static String firstMatch(String s, String regex) {
        Matcher m = Pattern.compile(regex).matcher(s);
        return m.find() ? m.group(1) : null;
    }
}

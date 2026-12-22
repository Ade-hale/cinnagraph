package dev.cinnagraph;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;

/**
 * diff-impact: map a git diff onto the graph and report what a change
 * touches — affected endpoints, tables, listeners and scheduled jobs —
 * with a deterministic risk grade. Changed lines are mapped to methods
 * (name/arity) by re-reading the current source file; anything that
 * cannot be mapped to a method falls back to a class-level seed and is
 * labelled as such, never silently dropped.
 */
final class DiffImpact {
    record ChangedFile(String path, String oldPath, boolean added, boolean deleted,
                       List<Integer> newLines, List<String> contexts) {}
    static final class Item {
        String path, nodeId, label, kind, risk = "low";
        final List<String> methods = new ArrayList<>();
        final List<String> reasons = new ArrayList<>();
        boolean classLevel;
    }
    static final class Result {
        final List<Item> items = new ArrayList<>();
        final List<String> unmapped = new ArrayList<>();
        final Set<String> endpoints = new TreeSet<>(), tables = new TreeSet<>(),
            topics = new TreeSet<>(), scheduled = new TreeSet<>(), services = new TreeSet<>();
        String risk = "low";
        final List<String> reasons = new ArrayList<>();
        /** Test classes that reference a changed (direct) or affected
         *  (indirect) class/method: fqn -> why. */
        final Map<String, String> tests = new TreeMap<>();
    }

    // ---------- unified diff parsing ----------

    static List<ChangedFile> parsePatch(String patch) {
        List<ChangedFile> out = new ArrayList<>();
        String path = null, oldPath = null;
        boolean added = false, deleted = false;
        List<Integer> newLines = new ArrayList<>();
        List<String> contexts = new ArrayList<>();
        int newLine = -1;
        for (String line : patch.split("\n", -1)) {
            if (line.startsWith("diff --git ")) {
                if (path != null) out.add(new ChangedFile(path, oldPath, added, deleted, newLines, contexts));
                path = null; oldPath = null; added = false; deleted = false;
                newLines = new ArrayList<>(); contexts = new ArrayList<>(); newLine = -1;
                Matcher m = Pattern.compile("diff --git a/(.*) b/(.*)$").matcher(line);
                if (m.find()) { oldPath = m.group(1); path = m.group(2); }
            } else if (line.startsWith("new file")) added = true;
            else if (line.startsWith("deleted file")) deleted = true;
            else if (line.startsWith("rename from ")) oldPath = line.substring(12).trim();
            else if (line.startsWith("rename to ")) path = line.substring(10).trim();
            else if (line.startsWith("--- ")) {
                String p = line.substring(4).trim();
                if (p.equals("/dev/null")) added = true;
                else if (p.startsWith("a/")) oldPath = p.substring(2);
            } else if (line.startsWith("+++ ")) {
                String p = line.substring(4).trim();
                if (p.equals("/dev/null")) { deleted = true; if (path == null) path = oldPath; }
                else if (p.startsWith("b/")) path = p.substring(2);
            } else if (line.startsWith("@@")) {
                Matcher m = Pattern.compile("@@ -\\d+(?:,\\d+)? \\+(\\d+)(?:,\\d+)? @@ ?(.*)$").matcher(line);
                if (m.find()) {
                    newLine = Integer.parseInt(m.group(1));
                    if (!m.group(2).isBlank()) contexts.add(m.group(2).trim());
                }
            } else if (newLine >= 0) {
                if (line.startsWith("+")) { newLines.add(newLine); newLine++; }
                else if (line.startsWith("-")) { /* deleted line: no new-side number */ }
                else if (line.startsWith("\\")) { /* no newline marker */ }
                else newLine++;
            }
        }
        if (path != null) out.add(new ChangedFile(path, oldPath, added, deleted, newLines, contexts));
        return out;
    }

    // ---------- analysis ----------

    static Result analyze(Graph g, Path root, List<ChangedFile> files) {
        return analyze(g, root, files, Set.of());
    }
    static Result analyze(Graph g, Path root, List<ChangedFile> files, Set<String> excludes) {
        Result r = new Result();
        Map<String, Node> byFile = new HashMap<>();
        for (Node n : g.nodes.values())
            if (n.attrs.containsKey("file")) byFile.put(n.attrs.get("file").replace('\\', '/'), n);
        Set<String> allReverse = new LinkedHashSet<>(), allForward = new LinkedHashSet<>();

        for (ChangedFile f : files) {
            Item item = new Item();
            item.path = f.path();
            Node node = byFile.get(f.path());
            if (node == null && f.path().endsWith(".xml")) {
                String base = f.path().substring(f.path().lastIndexOf('/') + 1).replace(".xml", "");
                node = g.nodes.values().stream()
                    .filter(n -> n.kind.equals("mapper") && n.label.equals(base)).findFirst().orElse(null);
            }
            if (node == null && f.deleted()) {
                String base = f.path().substring(f.path().lastIndexOf('/') + 1).replace(".java", "");
                node = g.nodes.values().stream()
                    .filter(n -> n.label.equals(base) && n.attrs.containsKey("file")).findFirst().orElse(null);
            }
            if (node == null) {
                classifyUnmapped(r, item, f);
                r.items.add(item);
                continue;
            }
            item.nodeId = node.id; item.label = node.label; item.kind = node.kind;
            if (f.deleted()) {
                item.classLevel = true;
                item.reasons.add("file deleted");
            } else if (f.added()) {
                item.classLevel = true;
                item.reasons.add("new file (whole class)");
            } else {
                item.methods.addAll(changedMethods(g, root, f, node));
                if (item.methods.isEmpty()) {
                    item.classLevel = true;
                    item.reasons.add("no changed line maps to a method (class-level change)");
                }
            }
            String nodeId = node.id;
            List<String[]> seeds = item.classLevel
                ? List.<String[]>of(new String[]{nodeId, null})
                : item.methods.stream().map(m -> new String[]{nodeId, m}).toList();
            Set<String> reverse = Main.reverseMethod(g, seeds);
            Set<String> forward = forwardMethod(g, seeds);
            allReverse.addAll(reverse); allForward.addAll(forward);
            grade(item, node, g, reverse, forward);
            r.items.add(item);
        }

        collect(r, g, allReverse, true);
        collect(r, g, allForward, false);
        findTests(r, g, root, files, excludes, allReverse, allForward);
        for (Item item : r.items) {
            if (rank(item.risk) > rank(r.risk)) r.risk = item.risk;
            for (String reason : item.reasons)
                if (!r.reasons.contains(reason)) r.reasons.add(reason);
        }
        if (r.items.isEmpty()) r.reasons.add("empty diff");
        return r;
    }

    static void classifyUnmapped(Result r, Item item, ChangedFile f) {
        String p = f.path();
        String base = p.substring(p.lastIndexOf('/') + 1);
        if (base.matches("application(-[\\w]+)?\\.(yml|yaml|properties)")) {
            item.kind = "config"; item.label = base; item.risk = "high";
            item.reasons.add("runtime configuration changed");
        } else if (base.equals("pom.xml") || base.startsWith("build.gradle") || base.startsWith("settings.gradle")) {
            item.kind = "build"; item.label = base; item.risk = "medium";
            item.reasons.add("build/dependency definition changed");
        } else if (p.contains("/src/test/") || base.endsWith("Test.java") || base.endsWith("Tests.java")) {
            item.kind = "test"; item.label = base;
            item.reasons.add("test code only");
            r.unmapped.add(p);
        } else {
            item.kind = "other"; item.label = base;
            item.reasons.add(f.deleted() ? "deleted file not in graph" : "not a graph node");
            if (f.deleted() && p.endsWith(".java")) item.risk = "high";
            r.unmapped.add(p);
        }
    }

    static void grade(Item item, Node node, Graph g, Set<String> reverse, Set<String> forward) {
        long endpoints = countKind(g, reverse, "endpoint");
        long scheduled = countKind(g, reverse, "scheduled");
        long topicsIn = countKind(g, reverse, "topic");
        // a table counts as written only when a writes edge is reachable
        // from a forward state at matching method scope (a sibling insert
        // statement on the same mapper does not make a read path a writer)
        List<String> writtenTables = new ArrayList<>();
        for (String state : forward) {
            int h = state.indexOf('\0');
            String id = stateId(state), scope = h > 0 ? state.substring(h + 1) : null;
            for (Edge e : g.out(id))
                if (e.kind.equals("writes")
                        && (scope == null || Main.methodMatches(scope, e.fromMethod))) {
                    String label = g.nodes.get(e.to).label;
                    if (!writtenTables.contains(label)) writtenTables.add(label);
                }
        }
        Collections.sort(writtenTables);
        boolean writesTable = !writtenTables.isEmpty();
        boolean publishes = g.out(node.id).stream().anyMatch(e -> e.kind.equals("publishes")
            && (item.classLevel || item.methods.stream().anyMatch(m -> Main.methodMatches(m, e.fromMethod))));
        String tx = node.attrs.getOrDefault("transactionalMethods", "");
        boolean txChanged = item.methods.stream()
            .anyMatch(m -> Arrays.asList(tx.split(",")).contains(Main.methodName(m)));
        switch (node.kind) {
            case "mapper", "repository", "entity" -> {
                item.risk = "high";
                item.reasons.add(node.kind + " changed (data access / table mapping)");
            }
            case "controller" -> {
                item.risk = "high";
                item.reasons.add("endpoint handler changed (API contract)");
            }
            case "feign", "dubbo" -> {
                item.risk = "high";
                item.reasons.add("remote client interface changed");
            }
            default -> {}
        }
        if (writesTable) {
            item.risk = "high";
            item.reasons.add("write path to table(s): " + String.join(", ", writtenTables));
        }
        if (txChanged) {
            if (rank(item.risk) < 3) item.risk = "high";
            item.reasons.add("transactional method changed");
        }
        if (rank(item.risk) < 2 && (endpoints > 0 || scheduled > 0 || topicsIn > 0 || publishes)) {
            item.risk = "medium";
            if (endpoints > 0) item.reasons.add("affects " + endpoints + " endpoint(s)");
            if (scheduled > 0) item.reasons.add("affects " + scheduled + " scheduled job(s)");
            if (topicsIn > 0) item.reasons.add("affects " + topicsIn + " listener topic(s)");
            if (publishes) item.reasons.add("publishes to a topic");
        }
        if (endpoints >= 10) {
            item.risk = "high";
            item.reasons.add("wide blast radius: " + endpoints + " endpoints");
        }
        if (item.reasons.isEmpty()) item.reasons.add("no endpoint/table/listener affected");
    }

    static int rank(String risk) {
        return switch (risk) { case "high" -> 3; case "medium" -> 2; default -> 1; };
    }
    static String stateId(String state) {
        int h = state.indexOf('\0');
        return h > 0 ? state.substring(0, h) : state;
    }
    static long countKind(Graph g, Set<String> states, String kind) {
        return states.stream().map(DiffImpact::stateId).distinct()
            .filter(id -> { Node n = g.nodes.get(id); return n != null && n.kind.equals(kind); })
            .count();
    }
    static void collect(Result r, Graph g, Set<String> states, boolean reverse) {
        for (String state : states) {
            Node n = g.nodes.get(stateId(state));
            if (n == null) continue;
            switch (n.kind) {
                case "endpoint" -> { if (reverse) r.endpoints.add(n.id); }
                case "scheduled" -> { if (reverse) r.scheduled.add(n.label); }
                case "topic" -> r.topics.add(n.label);
                case "table" -> { if (!reverse) r.tables.add(n.label); }
                case "service", "component" -> { if (reverse) r.services.add(n.label); }
                default -> {}
            }
        }
    }

    /** Forward method-scoped reachability from seed states [nodeId, methodOrNull]. */
    static Set<String> forwardMethod(Graph g, List<String[]> seeds) {
        Set<String> seen = new LinkedHashSet<>();
        Deque<String[]> dq = new ArrayDeque<>();
        for (String[] seed : seeds) {
            String key = seed[1] == null ? seed[0] : seed[0] + "\0" + seed[1];
            if (seen.add(key)) dq.add(seed);
        }
        while (!dq.isEmpty()) {
            String[] cur = dq.poll();
            String id = cur[0], scope = cur[1];
            if (scope != null)
                for (String callee : g.selfCalls.getOrDefault(id, Map.of())
                        .getOrDefault(scope, Set.of()))
                    if (seen.add(id + "\0" + callee)) dq.add(new String[]{id, callee});
            for (Edge e : g.out(id)) {
                if (scope != null && !Main.methodMatches(scope, e.fromMethod)
                        && !(e.fromMethod == null && e.kind.equals("implemented-by"))) continue;
                String next = e.toMethod != null ? e.toMethod
                    : (e.kind.equals("implemented-by") ? scope : null);
                String key = next == null ? e.to : e.to + "\0" + next;
                if (seen.add(key)) dq.add(new String[]{e.to, next});
            }
        }
        return seen;
    }

    // ---------- changed-line -> method mapping ----------

    /** Methods (name/arity) whose declaration range contains a changed line. */
    static List<String> changedMethods(Graph g, Path root, ChangedFile f, Node node) {
        Path file = root.resolve(f.path());
        List<String> lines;
        try { lines = Files.readAllLines(file); }
        catch (IOException e) { return List.of(); }
        Set<String> declared = g.declaredMethods.getOrDefault(node.id, Set.of());
        List<String> hit = new ArrayList<>();
        if (f.path().endsWith(".xml")) {
            // statement ranges: <select id="x"> ... </select>
            Pattern open = Pattern.compile("<(select|insert|update|delete)\\b[^>]*\\bid\\s*=\\s*\"([^\"]+)\"");
            String current = null;
            for (int i = 0; i < lines.size(); i++) {
                Matcher m = open.matcher(lines.get(i));
                if (m.find()) current = m.group(2);
                if (current != null && f.newLines().contains(i + 1)) {
                    String stmt = current;
                    declared.stream().filter(d -> Main.methodMatches(d, stmt) || Main.methodMatches(stmt, d))
                        .findFirst().ifPresent(d -> { if (!hit.contains(d)) hit.add(d); });
                    if (hit.stream().noneMatch(d -> Main.methodName(d).equals(stmt))) hit.add(stmt);
                }
                if (current != null && lines.get(i).matches(".*</(select|insert|update|delete)>.*"))
                    current = null;
            }
            return hit;
        }
        String src = stripCommentsKeepLines(String.join("\n", lines));
        int[] lineStart = new int[lines.size() + 1];
        for (int i = 0; i < lines.size(); i++)
            lineStart[i + 1] = lineStart[i] + lines.get(i).length() + 1;
        for (String key : declared) {
            String name = Main.methodName(key);
            Matcher m = Pattern.compile("\\b" + Pattern.quote(name) + "\\s*\\(").matcher(src);
            while (m.find()) {
                int openParen = src.indexOf('(', m.start());
                int closeParen = Scanner.matchParen(src, openParen);
                String params = src.substring(openParen + 1, Math.max(openParen + 1, closeParen));
                int arity = params.isBlank() ? 0 : Scanner.splitParams(params).size();
                if (key.contains("/") && !key.equals(name + "/" + arity)) continue;
                // declaration must be followed by { (body) or ; (abstract) after optional throws
                int j = closeParen + 1;
                while (j < src.length() && src.charAt(j) != '{' && src.charAt(j) != ';'
                        && src.charAt(j) != '=') j++;
                if (j >= src.length() || src.charAt(j) == '=') continue;
                // must look like a declaration, not a call: not preceded by '.',
                // and the segment since the last ; { } (annotations stripped)
                // carries a return type / modifiers and no = ( or ->
                int before = m.start() - 1;
                while (before >= 0 && Character.isWhitespace(src.charAt(before))) before--;
                if (before >= 0 && src.charAt(before) == '.') continue;
                int segStart = Math.max(Math.max(src.lastIndexOf(';', m.start()),
                    src.lastIndexOf('{', m.start())), src.lastIndexOf('}', m.start())) + 1;
                String seg = Scanner.stripAnns(src.substring(segStart, m.start())).trim();
                if (!seg.contains(" ") && !seg.contains("\t") || seg.contains("=")
                        || seg.contains("(") || seg.contains("->")
                        || seg.matches("(?s)(return|new|throw|case|yield)\\b.*")) continue;
                int startLine = lineOf(lineStart, m.start());
                // include annotation lines directly above
                while (startLine > 1 && lines.get(startLine - 2).trim().startsWith("@")) startLine--;
                int endLine = src.charAt(j) == '{'
                    ? lineOf(lineStart, Scanner.matchBrace(src, j)) : lineOf(lineStart, j);
                for (int changed : f.newLines())
                    if (changed >= startLine && changed <= endLine && !hit.contains(key)) hit.add(key);
            }
        }
        // pure deletions: fall back to hunk context naming a declared method
        if (hit.isEmpty() && f.newLines().isEmpty())
            for (String ctx : f.contexts())
                for (String key : declared)
                    if (ctx.contains(Main.methodName(key) + "(") && !hit.contains(key)) hit.add(key);
        return hit;
    }

    static int lineOf(int[] lineStart, int offset) {
        int lo = 0, hi = lineStart.length - 1;
        while (lo < hi) {
            int mid = (lo + hi + 1) / 2;
            if (lineStart[mid] <= offset) lo = mid; else hi = mid - 1;
        }
        return lo + 1;
    }

    static String stripCommentsKeepLines(String s) {
        StringBuilder b = new StringBuilder(s.length());
        boolean inStr = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (inStr) { b.append(c); if (c == '"' && s.charAt(i - 1) != '\\') inStr = false; continue; }
            if (c == '"') { inStr = true; b.append(c); continue; }
            if (c == '/' && i + 1 < s.length() && s.charAt(i + 1) == '/') {
                while (i < s.length() && s.charAt(i) != '\n') { b.append(' '); i++; }
                if (i < s.length()) b.append('\n');
                continue;
            }
            if (c == '/' && i + 1 < s.length() && s.charAt(i + 1) == '*') {
                b.append("  "); i += 2;
                while (i < s.length() && !(s.charAt(i) == '*' && i + 1 < s.length() && s.charAt(i + 1) == '/')) {
                    b.append(s.charAt(i) == '\n' ? '\n' : ' '); i++;
                }
                if (i < s.length()) { b.append("  "); i++; }
                continue;
            }
            b.append(c);
        }
        return b.toString();
    }

    // ---------- test-impact ----------

    /** Which tests should run for this diff: test classes under src/test
     *  that reference a changed class/method (direct), a class the change
     *  affects (indirect), or that changed themselves. Reference means an
     *  import / fully-qualified name / unambiguous simple name, plus a
     *  method-name call when the diff is method-scoped. */
    static void findTests(Result r, Graph g, Path root, List<ChangedFile> files,
                          Set<String> excludes, Set<String> reverse, Set<String> forward) {
        // changed targets: node id -> changed method names (empty = whole class)
        Map<String, Set<String>> direct = new LinkedHashMap<>();
        for (Item item : r.items)
            if (item.nodeId != null)
                direct.computeIfAbsent(item.nodeId, k -> new TreeSet<>())
                    .addAll(item.methods.stream().map(Main::methodName).toList());
        Set<String> affected = new TreeSet<>();
        reverse.forEach(st -> affected.add(stateId(st)));
        forward.forEach(st -> affected.add(stateId(st)));
        affected.removeAll(direct.keySet());
        // simple names shared by several graph nodes need an import to count
        Map<String, Long> labelCount = new HashMap<>();
        g.nodes.values().forEach(n -> labelCount.merge(n.label, 1L, Long::sum));

        Set<String> changedPaths = new HashSet<>();
        files.forEach(f -> changedPaths.add(f.path()));
        for (Path testFile : testFiles(root, excludes)) {
            String rel = root.relativize(testFile).toString().replace('\\', '/');
            String src;
            try { src = Scanner.stripComments(Files.readString(testFile)); }
            catch (IOException e) { continue; }
            String fqn = testClassName(rel, src);
            if (changedPaths.contains(rel)) {
                r.tests.put(fqn, "test file changed");
                continue;
            }
            String why = null;
            for (var e : direct.entrySet()) {
                Node n = g.nodes.get(e.getKey());
                if (n == null || !references(src, n, labelCount)) continue;
                if (!e.getValue().isEmpty()
                        && e.getValue().stream().noneMatch(m -> callsMethod(src, m))) {
                    why = "references changed " + n.label + " (other methods)";
                } else {
                    why = "references changed " + n.label
                        + (e.getValue().isEmpty() ? "" : "#" + String.join(", #", e.getValue()));
                }
                break;
            }
            if (why == null)
                for (String id : affected) {
                    Node n = g.nodes.get(id);
                    if (n == null || !n.attrs.containsKey("file")) continue;
                    if (references(src, n, labelCount)) {
                        why = "references affected " + n.label;
                        break;
                    }
                }
            if (why != null) r.tests.put(fqn, why);
        }
    }

    static List<Path> testFiles(Path root, Set<String> excludes) {
        List<Path> out = new ArrayList<>();
        try {
            Files.walkFileTree(root, new SimpleFileVisitor<>() {
                @Override public FileVisitResult visitFile(Path p,
                        java.nio.file.attribute.BasicFileAttributes attrs) {
                    String rel = root.relativize(p).toString().replace('\\', '/');
                    if ((rel.contains("/src/test/") || rel.startsWith("src/test/"))
                            && (rel.endsWith(".java") || rel.endsWith(".kt"))
                            && !rel.contains("/target/") && !rel.contains("/build/")
                            && !Scanner.excluded(rel, excludes)
                            && Files.isRegularFile(p)) {
                        try {
                            if (Files.size(p) <= Scanner.MAX_FILE_BYTES) out.add(p);
                        } catch (IOException ignored) {}
                    }
                    return FileVisitResult.CONTINUE;
                }
                @Override public FileVisitResult visitFileFailed(Path p, IOException e) {
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException ignored) {}
        out.sort(null);
        return out;
    }

    static String testClassName(String rel, String src) {
        String pkg = Scanner.firstGroup(src, Pattern.compile("\\bpackage\\s+([\\w.]+)"), "");
        String base = rel.substring(rel.lastIndexOf('/') + 1)
            .replaceAll("\\.(java|kt)$", "");
        return pkg.isEmpty() ? base : pkg + "." + base;
    }

    /** Does test source reference this class? FQN anywhere, an import of
     *  it, or its simple name as a word when that name is unambiguous in
     *  the graph (or the test lives in the same package). */
    static boolean references(String src, Node n, Map<String, Long> labelCount) {
        if (src.contains(n.id)) return true;
        if (!Pattern.compile("\\b" + Pattern.quote(n.label) + "\\b").matcher(src).find())
            return false;
        if (labelCount.getOrDefault(n.label, 0L) <= 1) return true;
        String pkg = n.id.contains(".") ? n.id.substring(0, n.id.lastIndexOf('.')) : "";
        String testPkg = Scanner.firstGroup(src, Pattern.compile("\\bpackage\\s+([\\w.]+)"), "");
        return pkg.equals(testPkg)
            || src.contains("import " + n.id + ";")
            || src.contains("import " + pkg + ".*;");
    }
    static boolean callsMethod(String src, String method) {
        return Pattern.compile("[.:]\\s*" + Pattern.quote(method) + "\\s*\\(")
            .matcher(src).find()
            || src.contains("::" + method);
    }

    static String mavenTestCommand(Result r) {
        if (r.tests.isEmpty()) return null;
        return "mvn -Dtest=" + String.join(",", r.tests.keySet()) + " test";
    }
    static String gradleTestCommand(Result r) {
        if (r.tests.isEmpty()) return null;
        StringBuilder b = new StringBuilder("gradle test");
        r.tests.keySet().forEach(t -> b.append(" --tests \"").append(t).append('"'));
        return b.toString();
    }

    // ---------- rendering ----------

    static String renderText(Result r) {
        StringBuilder b = new StringBuilder();
        b.append("diff impact — risk: ").append(r.risk.toUpperCase(Locale.ROOT)).append('\n');
        for (String reason : r.reasons) b.append("  - ").append(reason).append('\n');
        b.append("changed:\n");
        for (Item item : r.items) {
            b.append("  ").append(item.path).append("  [").append(item.risk).append("] ");
            if (item.nodeId != null) b.append(item.kind).append(' ').append(item.label);
            else b.append(item.kind);
            if (!item.methods.isEmpty()) b.append(" #").append(String.join(", #", item.methods));
            if (item.classLevel && item.nodeId != null) b.append(" (class-level)");
            b.append('\n');
        }
        section(b, "affected endpoints", r.endpoints);
        section(b, "affected tables", r.tables);
        section(b, "affected topics/listeners", r.topics);
        section(b, "affected scheduled jobs", r.scheduled);
        section(b, "affected services", r.services);
        if (!r.unmapped.isEmpty()) section(b, "unmapped files", new TreeSet<>(r.unmapped));
        b.append("affected tests (").append(r.tests.size()).append("):\n");
        r.tests.forEach((t, why) -> b.append("  ").append(t).append(" — ").append(why).append('\n'));
        if (!r.tests.isEmpty()) {
            b.append("run: ").append(mavenTestCommand(r)).append('\n');
            b.append(" or: ").append(gradleTestCommand(r)).append('\n');
        }
        return b.toString();
    }
    static void section(StringBuilder b, String title, Set<String> values) {
        b.append(title).append(" (").append(values.size()).append("):\n");
        values.forEach(v -> b.append("  ").append(v).append('\n'));
    }

    static String renderMarkdown(Result r) {
        StringBuilder b = new StringBuilder();
        b.append("## Cinnagraph diff impact\n\n");
        b.append("**Risk: ").append(r.risk.toUpperCase(Locale.ROOT)).append("**");
        if (!r.reasons.isEmpty()) b.append(" — ").append(String.join("; ", r.reasons));
        b.append("\n\n### Changed\n\n| File | Node | Methods | Risk |\n|---|---|---|---|\n");
        for (Item item : r.items) {
            b.append("| `").append(item.path).append("` | ");
            b.append(item.nodeId != null ? item.kind + " " + item.label : item.kind);
            b.append(" | ").append(item.methods.isEmpty()
                ? (item.classLevel && item.nodeId != null ? "(class-level)" : "—")
                : "`" + String.join("`, `", item.methods) + "`");
            b.append(" | ").append(item.risk).append(" |\n");
        }
        mdSection(b, "Affected endpoints", r.endpoints);
        mdSection(b, "Affected tables", r.tables);
        mdSection(b, "Affected topics / listeners", r.topics);
        mdSection(b, "Affected scheduled jobs", r.scheduled);
        if (!r.unmapped.isEmpty())
            b.append("\n_Unmapped files (not graph nodes): ")
             .append(String.join(", ", r.unmapped.stream().map(p -> "`" + p + "`").toList()))
             .append("_\n");
        b.append("\n### Affected tests (").append(r.tests.size()).append(")\n\n");
        if (r.tests.isEmpty()) b.append("None found under src/test.\n");
        else {
            r.tests.forEach((t, why) -> b.append("- `").append(t).append("` — ").append(why).append("\n"));
            b.append("\n```bash\n").append(mavenTestCommand(r)).append("\n")
             .append(gradleTestCommand(r)).append("\n```\n");
        }
        b.append("\n_Generated by `cinnagraph diff-impact`._\n");
        return b.toString();
    }
    static void mdSection(StringBuilder b, String title, Set<String> values) {
        b.append("\n### ").append(title).append(" (").append(values.size()).append(")\n\n");
        if (values.isEmpty()) b.append("None.\n");
        else values.forEach(v -> b.append("- `").append(v).append("`\n"));
    }

    static String renderJson(Result r) {
        StringBuilder b = new StringBuilder();
        b.append("{\"risk\": \"").append(r.risk).append("\", \"reasons\": ").append(jsonList(r.reasons));
        b.append(", \"changed\": [");
        for (int i = 0; i < r.items.size(); i++) {
            Item item = r.items.get(i);
            if (i > 0) b.append(", ");
            b.append("{\"path\": \"").append(Json.esc(item.path)).append("\", \"kind\": \"")
             .append(item.kind).append("\", \"node\": ")
             .append(item.nodeId == null ? "null" : "\"" + Json.esc(item.nodeId) + "\"")
             .append(", \"methods\": ").append(jsonList(item.methods))
             .append(", \"classLevel\": ").append(item.classLevel)
             .append(", \"risk\": \"").append(item.risk).append("\", \"reasons\": ")
             .append(jsonList(item.reasons)).append('}');
        }
        b.append("], \"affected\": {\"endpoints\": ").append(jsonList(r.endpoints))
         .append(", \"tables\": ").append(jsonList(r.tables))
         .append(", \"topics\": ").append(jsonList(r.topics))
         .append(", \"scheduled\": ").append(jsonList(r.scheduled))
         .append(", \"services\": ").append(jsonList(r.services))
         .append("}, \"unmapped\": ").append(jsonList(r.unmapped))
         .append(", \"tests\": [");
        int ti = 0;
        for (var e : r.tests.entrySet()) {
            if (ti++ > 0) b.append(", ");
            b.append("{\"class\": \"").append(Json.esc(e.getKey()))
             .append("\", \"why\": \"").append(Json.esc(e.getValue())).append("\"}");
        }
        b.append("], \"testCommands\": {\"maven\": ")
         .append(r.tests.isEmpty() ? "null" : "\"" + Json.esc(mavenTestCommand(r)) + "\"")
         .append(", \"gradle\": ")
         .append(r.tests.isEmpty() ? "null" : "\"" + Json.esc(gradleTestCommand(r)) + "\"")
         .append("}}\n");
        return b.toString();
    }
    static String jsonList(Collection<String> values) {
        StringBuilder b = new StringBuilder("[");
        int i = 0;
        for (String v : values) {
            if (i++ > 0) b.append(", ");
            b.append('"').append(Json.esc(v)).append('"');
        }
        return b.append(']').toString();
    }
}

package dev.cinnagraph;

import java.util.*;

/**
 * hotspots and tx-report: two read-only views over the graph.
 *
 * hotspots ranks what everything else depends on — classes and
 * methods by incoming edges, tables by how many endpoints reach
 * them. Those are the places where a change hurts most, which is
 * exactly where review and tests should concentrate.
 *
 * tx-report walks every entry chain (endpoint, scheduled job, topic
 * listener) that writes a table and lists the ones where no method
 * or class on the chain carries @Transactional. A write without a
 * transaction boundary is not automatically a bug — single-statement
 * writes are atomic on their own — so each row says how many tables
 * the chain writes; multi-table chains are the ones to look at first.
 */
final class Reports {
    record Rank(String label, String id, long count, String note) {}
    static final class Hotspots {
        final List<Rank> classes = new ArrayList<>();
        final List<Rank> methods = new ArrayList<>();
        final List<Rank> tables = new ArrayList<>();
    }
    record TxFinding(String entry, String table, String writer,
                     int tablesWritten, String chain) {}
    static final class TxResult {
        final List<TxFinding> findings = new ArrayList<>();
        int entriesChecked, writeChains, coveredChains;
    }

    static final Set<String> CLASS_KINDS = Set.of(
        "controller", "service", "component", "bean", "config",
        "mapper", "repository", "feign", "dubbo", "entity");

    // ---------- hotspots ----------

    static Hotspots hotspots(Graph g, int top) {
        Hotspots h = new Hotspots();
        Map<String, Set<String>> classCallers = new HashMap<>();
        Map<String, Set<String>> methodCallers = new HashMap<>();
        for (Edge e : g.edges.values()) {
            Node to = g.nodes.get(e.to);
            if (to == null || !CLASS_KINDS.contains(to.kind)) continue;
            if (e.from.equals(e.to)) continue;
            // entry edges (endpoint -> controller) would crown every
            // controller; hotspots are about code depending on code
            Node from = g.nodes.get(e.from);
            if (from != null && Set.of("endpoint", "scheduled", "topic").contains(from.kind))
                continue;
            classCallers.computeIfAbsent(e.to, k -> new HashSet<>()).add(e.from);
            if (e.toMethod != null)
                methodCallers.computeIfAbsent(e.to + "#" + e.toMethod, k -> new HashSet<>())
                    .add(e.from + (e.fromMethod == null ? "" : "#" + e.fromMethod));
        }
        classCallers.forEach((id, callers) -> {
            Node n = g.nodes.get(id);
            h.classes.add(new Rank(n.kind + " " + n.label, id, callers.size(),
                "distinct callers/injectors"));
        });
        methodCallers.forEach((key, callers) -> {
            int hash = key.lastIndexOf('#');
            Node n = g.nodes.get(key.substring(0, hash));
            h.methods.add(new Rank(n.label + "#" + key.substring(hash + 1), key,
                callers.size(), "distinct calling methods"));
        });
        for (Node t : g.nodes.values()) {
            if (!t.kind.equals("table")) continue;
            Set<String> endpoints = new TreeSet<>();
            long writers = 0, readers = 0;
            for (Edge e : g.in(t.id)) {
                if (e.kind.equals("writes")) writers++;
                if (e.kind.equals("reads")) readers++;
            }
            // seed from the statement methods that touch this table,
            // not the table itself: a class-level seed would credit
            // every endpoint reaching the mapper with every table
            List<String[]> seeds = new ArrayList<>();
            for (Edge e : g.in(t.id))
                if (e.kind.equals("writes") || e.kind.equals("reads"))
                    seeds.add(new String[]{e.from, e.fromMethod});
            if (seeds.isEmpty())
                for (Edge e : g.in(t.id))
                    if (e.kind.equals("maps-to")) seeds.add(new String[]{e.from, null});
            Set<String> seen = Main.reverseMethod(g, seeds);
            for (String state : seen) {
                String id = state.contains("\u0000")
                    ? state.substring(0, state.indexOf('\u0000')) : state;
                Node n = g.nodes.get(id);
                if (n != null && n.kind.equals("endpoint")) endpoints.add(id);
            }
            if (!endpoints.isEmpty() || writers + readers > 0)
                h.tables.add(new Rank("table " + t.label, t.id, endpoints.size(),
                    writers + " write edges, " + readers + " read edges"));
        }
        Comparator<Rank> byCount = Comparator.comparingLong(Rank::count).reversed()
            .thenComparing(Rank::label);
        h.classes.sort(byCount); h.methods.sort(byCount); h.tables.sort(byCount);
        trim(h.classes, top); trim(h.methods, top); trim(h.tables, top);
        return h;
    }
    static void trim(List<Rank> list, int top) {
        if (top > 0 && list.size() > top) list.subList(top, list.size()).clear();
    }

    static String hotspotsText(Hotspots h, int top) {
        StringBuilder b = new StringBuilder();
        b.append("hotspots (top ").append(top).append(" each)\n");
        rankSection(b, "most depended-on classes", h.classes);
        rankSection(b, "most called methods", h.methods);
        rankSection(b, "tables reached by most endpoints", h.tables);
        return b.toString();
    }
    static void rankSection(StringBuilder b, String title, List<Rank> ranks) {
        b.append(title).append(":\n");
        if (ranks.isEmpty()) b.append("  (none)\n");
        ranks.forEach(r -> b.append("  ").append(r.count()).append("  ")
            .append(r.label()).append("  (").append(r.note()).append(")\n"));
    }
    static String hotspotsMarkdown(Hotspots h, int top) {
        StringBuilder b = new StringBuilder();
        b.append("## Cinnagraph hotspots (top ").append(top).append(")\n");
        rankMd(b, "Most depended-on classes", h.classes, "Callers");
        rankMd(b, "Most called methods", h.methods, "Calling methods");
        rankMd(b, "Tables reached by most endpoints", h.tables, "Endpoints");
        b.append("\n_Generated by `cinnagraph hotspots`._\n");
        return b.toString();
    }
    static void rankMd(StringBuilder b, String title, List<Rank> ranks, String countHead) {
        b.append("\n### ").append(title).append("\n\n");
        b.append("| ").append(countHead).append(" | Node | Note |\n|---|---|---|\n");
        ranks.forEach(r -> b.append("| ").append(r.count()).append(" | `")
            .append(r.label()).append("` | ").append(r.note()).append(" |\n"));
    }
    static String hotspotsJson(Hotspots h) {
        return "{\"classes\": " + ranksJson(h.classes)
            + ", \"methods\": " + ranksJson(h.methods)
            + ", \"tables\": " + ranksJson(h.tables) + "}\n";
    }
    static String ranksJson(List<Rank> ranks) {
        StringBuilder b = new StringBuilder("[");
        for (int i = 0; i < ranks.size(); i++) {
            if (i > 0) b.append(", ");
            Rank r = ranks.get(i);
            b.append("{\"label\": \"").append(Json.esc(r.label()))
             .append("\", \"id\": \"").append(Json.esc(r.id()))
             .append("\", \"count\": ").append(r.count())
             .append(", \"note\": \"").append(Json.esc(r.note())).append("\"}");
        }
        return b.append(']').toString();
    }

    // ---------- tx-report ----------

    static TxResult txReport(Graph g) {
        TxResult r = new TxResult();
        List<Node> entries = g.nodes.values().stream()
            .filter(n -> Set.of("endpoint", "scheduled", "topic").contains(n.kind))
            .sorted(Comparator.comparing(n -> n.id)).toList();
        for (Node entry : entries) {
            r.entriesChecked++;
            // DFS over method-scoped states, carrying the chain and
            // whether any hop so far is transactional.
            record Frame(String id, String scope, boolean tx, List<String> chain) {}
            Deque<Frame> stack = new ArrayDeque<>();
            Set<String> visited = new HashSet<>();
            stack.push(new Frame(entry.id, null, false, List.of(entry.id)));
            Map<String, TxFinding> byTable = new LinkedHashMap<>();
            Set<String> tablesWritten = new TreeSet<>();
            boolean anyWrite = false, anyCovered = false;
            while (!stack.isEmpty()) {
                Frame f = stack.pop();
                String key = f.id() + "#" + f.scope() + "#" + f.tx();
                if (!visited.add(key)) continue;
                Node node = g.nodes.get(f.id());
                boolean tx = f.tx() || isTransactional(node, f.scope());
                // intra-class calls stay in the same class, new scope
                if (f.scope() != null)
                    for (String callee : g.selfCalls.getOrDefault(f.id(), Map.of())
                            .getOrDefault(f.scope(), Set.of())) {
                        List<String> chain = new ArrayList<>(f.chain());
                        chain.add(label(g, f.id()) + "#" + Main.methodName(callee));
                        stack.push(new Frame(f.id(), callee, tx, chain));
                    }
                for (Edge e : g.out(f.id())) {
                    if (f.scope() != null && !Main.methodMatches(f.scope(), e.fromMethod)
                            && !(e.fromMethod == null && e.kind.equals("implemented-by")))
                        continue;
                    if (e.kind.equals("writes")) {
                        anyWrite = true;
                        Node table = g.nodes.get(e.to);
                        String tlabel = table == null ? e.to : table.label;
                        tablesWritten.add(tlabel);
                        if (tx) anyCovered = true;
                        else byTable.putIfAbsent(tlabel, new TxFinding(entry.id, tlabel,
                            label(g, f.id()) + (e.fromMethod == null ? ""
                                : "#" + Main.methodName(e.fromMethod)),
                            0, String.join(" -> ", f.chain()) + " -> table " + tlabel));
                        continue;
                    }
                    if (Set.of("reads", "maps-to", "injects", "defines").contains(e.kind))
                        continue;
                    String nextScope = e.toMethod != null ? e.toMethod
                        : e.kind.equals("implemented-by") ? f.scope() : null;
                    List<String> chain = new ArrayList<>(f.chain());
                    chain.add(label(g, e.to) + (nextScope == null ? ""
                        : "#" + Main.methodName(nextScope)));
                    stack.push(new Frame(e.to, nextScope, tx, chain));
                }
            }
            if (anyWrite) {
                r.writeChains++;
                if (byTable.isEmpty()) r.coveredChains++;
                for (TxFinding f : byTable.values())
                    r.findings.add(new TxFinding(f.entry(), f.table(), f.writer(),
                        tablesWritten.size(), f.chain()));
            } else if (anyCovered) {
                // unreachable today (covered implies a write), kept honest
                r.coveredChains++;
            }
        }
        r.findings.sort(Comparator.comparingInt(TxFinding::tablesWritten).reversed()
            .thenComparing(TxFinding::entry).thenComparing(TxFinding::table));
        return r;
    }
    static String label(Graph g, String id) {
        Node n = g.nodes.get(id);
        return n == null ? id : n.label;
    }
    static boolean isTransactional(Node node, String scope) {
        if (node == null) return false;
        if (node.attrs.containsKey("transactional")) return true;
        String methods = node.attrs.get("transactionalMethods");
        if (methods == null || scope == null) return false;
        String name = Main.methodName(scope);
        return Arrays.asList(methods.split(",")).contains(name);
    }

    static String txSummary(TxResult r) {
        long multi = r.findings.stream().filter(f -> f.tablesWritten() > 1).count();
        return r.findings.size() + " write chains without @Transactional ("
            + multi + " of them write more than one table) out of "
            + r.writeChains + " entry chains that write, "
            + r.entriesChecked + " entries checked";
    }
    static String txText(TxResult r) {
        StringBuilder b = new StringBuilder();
        b.append("tx-report (report only): ").append(txSummary(r)).append('\n');
        for (TxFinding f : r.findings)
            b.append("  ").append(f.entry()).append(" writes ").append(f.table())
             .append(" via ").append(f.writer())
             .append(" [chain writes ").append(f.tablesWritten()).append(" table(s)]\n")
             .append("    ").append(f.chain()).append('\n');
        if (!r.findings.isEmpty())
            b.append("note: a single-statement write is atomic without a transaction; "
                + "multi-table chains and read-then-write flows are the ones to check. "
                + "Programmatic transactions (TransactionTemplate) are not visible here.\n");
        return b.toString();
    }
    static String txMarkdown(TxResult r) {
        StringBuilder b = new StringBuilder();
        b.append("## Cinnagraph tx-report\n\n");
        b.append("Report only. **").append(txSummary(r)).append(".**\n\n");
        if (!r.findings.isEmpty()) {
            b.append("| Entry | Table | Writer | Tables in chain | Chain |\n")
             .append("|---|---|---|---|---|\n");
            r.findings.forEach(f -> b.append("| `").append(f.entry()).append("` | ")
                .append(f.table()).append(" | `").append(f.writer()).append("` | ")
                .append(f.tablesWritten()).append(" | ").append(f.chain()).append(" |\n"));
            b.append("\n_Single-statement writes are atomic without a transaction; "
                + "check multi-table chains first. Programmatic transactions "
                + "(TransactionTemplate) are not visible to this scan._\n");
        }
        b.append("\n_Generated by `cinnagraph tx-report`._\n");
        return b.toString();
    }
    static String txJson(TxResult r) {
        StringBuilder b = new StringBuilder();
        b.append("{\"entriesChecked\": ").append(r.entriesChecked)
         .append(", \"writeChains\": ").append(r.writeChains)
         .append(", \"coveredChains\": ").append(r.coveredChains)
         .append(", \"findings\": [");
        for (int i = 0; i < r.findings.size(); i++) {
            if (i > 0) b.append(", ");
            TxFinding f = r.findings.get(i);
            b.append("{\"entry\": \"").append(Json.esc(f.entry()))
             .append("\", \"table\": \"").append(Json.esc(f.table()))
             .append("\", \"writer\": \"").append(Json.esc(f.writer()))
             .append("\", \"tablesWritten\": ").append(f.tablesWritten())
             .append(", \"chain\": \"").append(Json.esc(f.chain())).append("\"}");
        }
        return b.append("]}\n").toString();
    }
}

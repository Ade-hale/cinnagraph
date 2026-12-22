package dev.cinnagraph;

import java.util.*;

/**
 * Mermaid export: a flowchart that renders directly in GitHub markdown.
 * Small graphs are drawn node by node, grouped in subgraphs by kind.
 * When the node count exceeds the budget the graph is aggregated by
 * kind (one node per kind, edge counts as labels) and a %% comment says
 * so; --focus/--depth draws the neighbourhood of one symbol instead.
 */
final class Mermaid {
    static final List<String> KIND_ORDER = List.of("endpoint", "scheduled", "topic",
        "controller", "service", "component", "config", "repository", "mapper",
        "entity", "table", "feign", "dubbo", "cache", "event", "bean");

    static String render(Graph g, String focus, int depth, int maxNodes) {
        Set<String> keep = null;
        if (focus != null) {
            keep = neighbourhood(g, focus, depth);
            if (keep.isEmpty()) return "%% no node matches: " + focus + "\nflowchart LR\n";
        }
        Set<String> keepSet = keep;
        List<Node> nodes = g.nodes.values().stream()
            .filter(n -> keepSet == null || keepSet.contains(n.id)).toList();
        if (keep == null && nodes.size() > maxNodes) return aggregated(g, maxNodes);
        StringBuilder b = new StringBuilder();
        if (focus != null)
            b.append("%% neighbourhood of ").append(focus).append(" (depth ").append(depth)
             .append("): ").append(nodes.size()).append(" of ").append(g.nodes.size())
             .append(" nodes\n");
        b.append("flowchart LR\n");
        Map<String, String> ids = new LinkedHashMap<>();
        int seq = 0;
        for (Node n : nodes) ids.put(n.id, "n" + (seq++));
        Map<String, List<Node>> byKind = new TreeMap<>(
            Comparator.comparingInt(k -> {
                int i = KIND_ORDER.indexOf(k);
                return i < 0 ? KIND_ORDER.size() : i;
            }));
        nodes.forEach(n -> byKind.computeIfAbsent(n.kind, k -> new ArrayList<>()).add(n));
        byKind.forEach((kind, list) -> {
            b.append("  subgraph ").append(kind).append('\n');
            list.stream().sorted(Comparator.comparing(n -> n.id)).forEach(n ->
                b.append("    ").append(ids.get(n.id)).append("[\"")
                 .append(esc(n.label)).append("\"]\n"));
            b.append("  end\n");
        });
        Map<String, Integer> edgeCounts = new TreeMap<>();
        for (Edge e : g.edges.values()) {
            if (!ids.containsKey(e.from) || !ids.containsKey(e.to)) continue;
            edgeCounts.merge(ids.get(e.from) + " -->|" + e.kind + "| " + ids.get(e.to),
                1, Integer::sum);
        }
        edgeCounts.forEach((edge, count) -> b.append("  ").append(edge)
            .append(count > 1 ? " %% x" + count : "").append('\n'));
        return b.toString();
    }

    static String aggregated(Graph g, int maxNodes) {
        StringBuilder b = new StringBuilder();
        b.append("%% aggregated by kind: ").append(g.nodes.size())
         .append(" nodes exceed --max-nodes ").append(maxNodes)
         .append("; use --focus <symbol> --depth <n> or raise --max-nodes\n");
        b.append("flowchart LR\n");
        Map<String, Long> kindCounts = new TreeMap<>();
        g.nodes.values().forEach(n -> kindCounts.merge(n.kind, 1L, Long::sum));
        kindCounts.forEach((kind, count) ->
            b.append("  ").append(kind).append("[\"").append(kind)
             .append(" (").append(count).append(")\"]\n"));
        Map<String, Integer> edgeCounts = new TreeMap<>();
        for (Edge e : g.edges.values()) {
            Node from = g.nodes.get(e.from), to = g.nodes.get(e.to);
            if (from == null || to == null) continue;
            edgeCounts.merge(from.kind + " -->|" + e.kind + "| " + to.kind, 1, Integer::sum);
        }
        edgeCounts.forEach((edge, count) ->
            b.append("  ").append(edge).append(" %% x").append(count).append('\n'));
        return b.toString();
    }

    static Set<String> neighbourhood(Graph g, String focus, int depth) {
        Set<String> seen = new LinkedHashSet<>();
        Deque<String[]> dq = new ArrayDeque<>();
        for (Node n : Main.match(g, focus)) {
            if (seen.add(n.id)) dq.add(new String[]{n.id, "0"});
        }
        while (!dq.isEmpty()) {
            String[] cur = dq.poll();
            int d = Integer.parseInt(cur[1]);
            if (d >= depth) continue;
            Set<String> next = new TreeSet<>();
            g.out(cur[0]).forEach(e -> next.add(e.to));
            g.in(cur[0]).forEach(e -> next.add(e.from));
            for (String id : next)
                if (seen.add(id)) dq.add(new String[]{id, String.valueOf(d + 1)});
        }
        return seen;
    }

    static String esc(String label) {
        return label.replace("\"", "#quot;").replace("\n", " ");
    }
}

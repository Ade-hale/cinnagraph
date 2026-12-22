package dev.cinnagraph;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/**
 * graph-diff: compare two graph.json snapshots (before/after a change,
 * or two branches) and report what moved — endpoints and tables first,
 * then every added/removed node and edge. Markdown output is meant for
 * CI job summaries and PR comments: an architecture change report that
 * reads the same way every time.
 */
final class GraphDiff {
    record GNode(String id, String kind, String label, Map<String, String> attrs) {}
    record GEdge(String from, String to, String kind, String label,
                 String fromMethod, String toMethod) {
        String key() {
            return from + "|" + to + "|" + kind + "|" + label + "|"
                + (fromMethod == null ? "" : fromMethod) + "|"
                + (toMethod == null ? "" : toMethod);
        }
        String display() {
            return from + (fromMethod == null ? "" : "#" + fromMethod)
                + " -[" + kind + "]-> " + to + (toMethod == null ? "" : "#" + toMethod)
                + (label == null || label.isBlank() ? "" : " (" + label + ")");
        }
    }
    static final class Snapshot {
        final Map<String, GNode> nodes = new LinkedHashMap<>();
        final Map<String, GEdge> edges = new LinkedHashMap<>();
    }
    static final class Result {
        final List<GNode> addedNodes = new ArrayList<>(), removedNodes = new ArrayList<>();
        final List<String> changedNodes = new ArrayList<>();
        final List<GEdge> addedEdges = new ArrayList<>(), removedEdges = new ArrayList<>();
        int oldNodes, newNodes, oldEdges, newEdges;
        boolean empty() {
            return addedNodes.isEmpty() && removedNodes.isEmpty() && changedNodes.isEmpty()
                && addedEdges.isEmpty() && removedEdges.isEmpty();
        }
        List<GNode> addedKind(String kind) { return byKind(addedNodes, kind); }
        List<GNode> removedKind(String kind) { return byKind(removedNodes, kind); }
        static List<GNode> byKind(List<GNode> nodes, String kind) {
            return nodes.stream().filter(n -> n.kind().equals(kind)).toList();
        }
    }

    static Snapshot load(Path file) throws IOException {
        Object root = new JsonParser(Files.readString(file)).parse();
        if (!(root instanceof Map<?, ?> map))
            throw new IOException("not a graph.json object: " + file);
        Snapshot s = new Snapshot();
        for (Object o : list(map.get("nodes"))) {
            if (!(o instanceof Map<?, ?> n) || n.get("id") == null) continue;
            Map<String, String> attrs = new TreeMap<>();
            if (n.get("attrs") instanceof Map<?, ?> am)
                am.forEach((k, v) -> attrs.put(String.valueOf(k), String.valueOf(v)));
            GNode node = new GNode(str(n.get("id")), str(n.get("kind")), str(n.get("label")), attrs);
            s.nodes.put(node.id(), node);
        }
        for (Object o : list(map.get("edges"))) {
            if (!(o instanceof Map<?, ?> e) || e.get("from") == null || e.get("to") == null) continue;
            GEdge edge = new GEdge(str(e.get("from")), str(e.get("to")), str(e.get("kind")),
                str(e.get("label")), strOrNull(e.get("fromMethod")), strOrNull(e.get("toMethod")));
            s.edges.put(edge.key(), edge);
        }
        return s;
    }
    static List<?> list(Object o) { return o instanceof List<?> l ? l : List.of(); }
    static String str(Object o) { return o == null ? "" : String.valueOf(o); }
    static String strOrNull(Object o) { return o == null ? null : String.valueOf(o); }

    static Result diff(Snapshot oldS, Snapshot newS) {
        Result r = new Result();
        r.oldNodes = oldS.nodes.size(); r.newNodes = newS.nodes.size();
        r.oldEdges = oldS.edges.size(); r.newEdges = newS.edges.size();
        for (GNode n : newS.nodes.values())
            if (!oldS.nodes.containsKey(n.id())) r.addedNodes.add(n);
        for (GNode n : oldS.nodes.values()) {
            GNode cur = newS.nodes.get(n.id());
            if (cur == null) { r.removedNodes.add(n); continue; }
            List<String> changes = new ArrayList<>();
            if (!n.kind().equals(cur.kind())) changes.add("kind " + n.kind() + " -> " + cur.kind());
            if (!n.label().equals(cur.label())) changes.add("label " + n.label() + " -> " + cur.label());
            Set<String> keys = new TreeSet<>();
            keys.addAll(n.attrs().keySet()); keys.addAll(cur.attrs().keySet());
            for (String k : keys) {
                String a = n.attrs().get(k), b = cur.attrs().get(k);
                if (!Objects.equals(a, b))
                    changes.add(k + ": " + (a == null ? "(none)" : a) + " -> " + (b == null ? "(none)" : b));
            }
            if (!changes.isEmpty())
                r.changedNodes.add(cur.kind() + " " + cur.id() + " (" + String.join("; ", changes) + ")");
        }
        for (GEdge e : newS.edges.values())
            if (!oldS.edges.containsKey(e.key())) r.addedEdges.add(e);
        for (GEdge e : oldS.edges.values())
            if (!newS.edges.containsKey(e.key())) r.removedEdges.add(e);
        Comparator<GNode> byId = Comparator.comparing(GNode::id);
        r.addedNodes.sort(byId); r.removedNodes.sort(byId);
        Collections.sort(r.changedNodes);
        r.addedEdges.sort(Comparator.comparing(GEdge::key));
        r.removedEdges.sort(Comparator.comparing(GEdge::key));
        return r;
    }

    // ---------- rendering ----------

    static String renderText(Result r, String oldName, String newName) {
        StringBuilder b = new StringBuilder();
        b.append("graph diff ").append(oldName).append(" -> ").append(newName)
         .append(": nodes ").append(r.oldNodes).append(" -> ").append(r.newNodes)
         .append(", edges ").append(r.oldEdges).append(" -> ").append(r.newEdges).append('\n');
        if (r.empty()) return b.append("no architecture change\n").toString();
        nodeSection(b, "endpoints added", r.addedKind("endpoint"));
        nodeSection(b, "endpoints removed", r.removedKind("endpoint"));
        nodeSection(b, "tables added", r.addedKind("table"));
        nodeSection(b, "tables removed", r.removedKind("table"));
        nodeSection(b, "nodes added", r.addedNodes);
        nodeSection(b, "nodes removed", r.removedNodes);
        if (!r.changedNodes.isEmpty()) {
            b.append("nodes changed (").append(r.changedNodes.size()).append("):\n");
            r.changedNodes.forEach(c -> b.append("  ~ ").append(c).append('\n'));
        }
        edgeSection(b, "edges added", r.addedEdges, "+");
        edgeSection(b, "edges removed", r.removedEdges, "-");
        return b.toString();
    }
    static void nodeSection(StringBuilder b, String title, List<GNode> nodes) {
        if (nodes.isEmpty()) return;
        b.append(title).append(" (").append(nodes.size()).append("):\n");
        nodes.forEach(n -> b.append("  ").append(n.kind()).append(' ').append(n.id()).append('\n'));
    }
    static void edgeSection(StringBuilder b, String title, List<GEdge> edges, String sign) {
        if (edges.isEmpty()) return;
        b.append(title).append(" (").append(edges.size()).append("):\n");
        edges.forEach(e -> b.append("  ").append(sign).append(' ').append(e.display()).append('\n'));
    }

    static String renderMarkdown(Result r, String oldName, String newName) {
        StringBuilder b = new StringBuilder();
        b.append("## Cinnagraph architecture change\n\n");
        b.append("`").append(oldName).append("` -> `").append(newName).append("`: nodes ")
         .append(r.oldNodes).append(" -> ").append(r.newNodes).append(", edges ")
         .append(r.oldEdges).append(" -> ").append(r.newEdges).append(".\n");
        if (r.empty()) return b.append("\nNo architecture change.\n").toString();
        mdNodes(b, "Endpoints added", r.addedKind("endpoint"));
        mdNodes(b, "Endpoints removed", r.removedKind("endpoint"));
        mdNodes(b, "Tables added", r.addedKind("table"));
        mdNodes(b, "Tables removed", r.removedKind("table"));
        mdNodes(b, "Nodes added", r.addedNodes);
        mdNodes(b, "Nodes removed", r.removedNodes);
        if (!r.changedNodes.isEmpty()) {
            b.append("\n### Nodes changed (").append(r.changedNodes.size()).append(")\n\n");
            r.changedNodes.forEach(c -> b.append("- ~ `").append(c).append("`\n"));
        }
        mdEdges(b, "Edges added", r.addedEdges, "+");
        mdEdges(b, "Edges removed", r.removedEdges, "-");
        b.append("\n_Generated by `cinnagraph graph-diff`._\n");
        return b.toString();
    }
    static void mdNodes(StringBuilder b, String title, List<GNode> nodes) {
        if (nodes.isEmpty()) return;
        b.append("\n### ").append(title).append(" (").append(nodes.size()).append(")\n\n");
        nodes.forEach(n -> b.append("- `").append(n.kind()).append(' ').append(n.id()).append("`\n"));
    }
    static void mdEdges(StringBuilder b, String title, List<GEdge> edges, String sign) {
        if (edges.isEmpty()) return;
        b.append("\n### ").append(title).append(" (").append(edges.size()).append(")\n\n");
        edges.forEach(e -> b.append("- ").append(sign).append(" `").append(e.display()).append("`\n"));
    }

    static String renderJson(Result r) {
        StringBuilder b = new StringBuilder();
        b.append("{\"old\": {\"nodes\": ").append(r.oldNodes).append(", \"edges\": ").append(r.oldEdges)
         .append("}, \"new\": {\"nodes\": ").append(r.newNodes).append(", \"edges\": ").append(r.newEdges)
         .append("}, \"addedNodes\": ").append(nodeJson(r.addedNodes))
         .append(", \"removedNodes\": ").append(nodeJson(r.removedNodes))
         .append(", \"changedNodes\": ").append(DiffImpact.jsonList(r.changedNodes))
         .append(", \"addedEdges\": ").append(edgeJson(r.addedEdges))
         .append(", \"removedEdges\": ").append(edgeJson(r.removedEdges)).append("}\n");
        return b.toString();
    }
    static String nodeJson(List<GNode> nodes) {
        StringBuilder b = new StringBuilder("[");
        for (int i = 0; i < nodes.size(); i++) {
            if (i > 0) b.append(", ");
            GNode n = nodes.get(i);
            b.append("{\"id\": \"").append(Json.esc(n.id())).append("\", \"kind\": \"")
             .append(Json.esc(n.kind())).append("\", \"label\": \"")
             .append(Json.esc(n.label())).append("\"}");
        }
        return b.append(']').toString();
    }
    static String edgeJson(List<GEdge> edges) {
        StringBuilder b = new StringBuilder("[");
        for (int i = 0; i < edges.size(); i++) {
            if (i > 0) b.append(", ");
            GEdge e = edges.get(i);
            b.append("{\"from\": \"").append(Json.esc(e.from())).append("\", \"to\": \"")
             .append(Json.esc(e.to())).append("\", \"kind\": \"").append(Json.esc(e.kind()))
             .append("\", \"label\": \"").append(Json.esc(e.label())).append('"');
            if (e.fromMethod() != null)
                b.append(", \"fromMethod\": \"").append(Json.esc(e.fromMethod())).append('"');
            if (e.toMethod() != null)
                b.append(", \"toMethod\": \"").append(Json.esc(e.toMethod())).append('"');
            b.append('}');
        }
        return b.append(']').toString();
    }
}

/** Small strict-enough JSON parser for graph.json snapshots. Malformed
 *  input fails with the offset, never a stack trace in the user's face. */
final class JsonParser {
    private final String s;
    private int i;
    JsonParser(String s) { this.s = s; }
    Object parse() throws IOException {
        Object v = value(0);
        ws();
        if (i < s.length()) throw err("trailing content");
        return v;
    }
    IOException err(String what) { return new IOException("invalid JSON at offset " + i + ": " + what); }
    void ws() { while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++; }
    Object value(int depth) throws IOException {
        if (depth > 64) throw err("nested too deep");
        ws();
        if (i >= s.length()) throw err("unexpected end");
        char c = s.charAt(i);
        return switch (c) {
            case '{' -> object(depth);
            case '[' -> array(depth);
            case '"' -> string();
            case 't' -> literal("true", Boolean.TRUE);
            case 'f' -> literal("false", Boolean.FALSE);
            case 'n' -> literal("null", null);
            default -> number();
        };
    }
    Object literal(String word, Object v) throws IOException {
        if (!s.startsWith(word, i)) throw err("bad literal");
        i += word.length();
        return v;
    }
    Map<String, Object> object(int depth) throws IOException {
        Map<String, Object> out = new LinkedHashMap<>();
        i++; ws();
        if (i < s.length() && s.charAt(i) == '}') { i++; return out; }
        while (true) {
            ws();
            if (i >= s.length() || s.charAt(i) != '"') throw err("expected object key");
            String key = string();
            ws();
            if (i >= s.length() || s.charAt(i) != ':') throw err("expected ':'");
            i++;
            out.put(key, value(depth + 1));
            ws();
            if (i < s.length() && s.charAt(i) == ',') { i++; continue; }
            if (i < s.length() && s.charAt(i) == '}') { i++; return out; }
            throw err("expected ',' or '}'");
        }
    }
    List<Object> array(int depth) throws IOException {
        List<Object> out = new ArrayList<>();
        i++; ws();
        if (i < s.length() && s.charAt(i) == ']') { i++; return out; }
        while (true) {
            out.add(value(depth + 1));
            ws();
            if (i < s.length() && s.charAt(i) == ',') { i++; continue; }
            if (i < s.length() && s.charAt(i) == ']') { i++; return out; }
            throw err("expected ',' or ']'");
        }
    }
    String string() throws IOException {
        StringBuilder b = new StringBuilder();
        i++;
        while (i < s.length()) {
            char c = s.charAt(i++);
            if (c == '"') return b.toString();
            if (c == '\\') {
                if (i >= s.length()) break;
                char e = s.charAt(i++);
                switch (e) {
                    case '"' -> b.append('"');
                    case '\\' -> b.append('\\');
                    case '/' -> b.append('/');
                    case 'b' -> b.append('\b');
                    case 'f' -> b.append('\f');
                    case 'n' -> b.append('\n');
                    case 'r' -> b.append('\r');
                    case 't' -> b.append('\t');
                    case 'u' -> {
                        if (i + 4 > s.length()) throw err("bad \\u escape");
                        try { b.append((char) Integer.parseInt(s.substring(i, i + 4), 16)); }
                        catch (NumberFormatException ex) { throw err("bad \\u escape"); }
                        i += 4;
                    }
                    default -> throw err("bad escape \\" + e);
                }
            } else b.append(c);
        }
        throw err("unterminated string");
    }
    Object number() throws IOException {
        int start = i;
        while (i < s.length() && "-+0123456789.eE".indexOf(s.charAt(i)) >= 0) i++;
        if (start == i) throw err("unexpected character '" + s.charAt(i) + "'");
        try { return Double.parseDouble(s.substring(start, i)); }
        catch (NumberFormatException e) { throw err("bad number"); }
    }
}

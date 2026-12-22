package dev.cinnagraph;

import java.util.*;
import java.util.regex.*;

/**
 * Profile view of the graph: which nodes actually wire up under a given
 * Spring profile. A node is inactive when its @Profile expression does
 * not match, or its @ConditionalOnProperty does not hold against
 * application.yml overlaid with application-{profile}.yml. Anything
 * unparseable stays active and is listed as unknown — guessing a bean
 * away is worse than keeping it.
 */
final class Profiles {
    static final class View {
        final String profile;
        final Set<String> active = new TreeSet<>(), inactive = new TreeSet<>(),
            unknown = new TreeSet<>();
        final Map<String, String> why = new TreeMap<>(); // node id -> reason when inactive/unknown
        View(String profile) { this.profile = profile; }
    }
    static final class Diff {
        final View a, b;
        final Set<String> onlyA = new TreeSet<>(), onlyB = new TreeSet<>(),
            both = new TreeSet<>(), neither = new TreeSet<>();
        Diff(View a, View b) { this.a = a; this.b = b; }
    }

    /** Effective properties for a profile: base config, then the
     *  profile-specific file wins key by key. */
    static Map<String, String> effectiveProps(Graph g, String profile) {
        Map<String, String> out = new HashMap<>(g.baseProperties);
        out.putAll(g.profileProperties.getOrDefault(profile, Map.of()));
        return out;
    }

    static View view(Graph g, String profile) {
        View v = new View(profile);
        Map<String, String> props = effectiveProps(g, profile);
        for (Node n : g.nodes.values()) {
            String verdict = null; // null = active
            String profileExpr = n.attrs.get("profile");
            if (profileExpr != null) {
                Boolean match = evalProfileExpr(profileExpr, profile);
                if (match == null) verdict = "unknown: @Profile(" + profileExpr + ") not parseable";
                else if (!match) verdict = "@Profile(" + profileExpr + ") does not match " + profile;
            }
            String cond = n.attrs.get("conditionalOnProperty");
            if (verdict == null && cond != null) {
                Boolean holds = evalConditional(cond, props);
                if (holds == null)
                    verdict = "unknown: @ConditionalOnProperty(" + cond + ") not parseable";
                else if (!holds)
                    verdict = "@ConditionalOnProperty(" + cond + ") does not hold under " + profile;
            }
            if (verdict == null) v.active.add(n.id);
            else if (verdict.startsWith("unknown:")) { v.unknown.add(n.id); v.why.put(n.id, verdict); }
            else { v.inactive.add(n.id); v.why.put(n.id, verdict); }
        }
        // endpoints/scheduled/topics whose handler class is inactive go
        // inactive too — the route does not exist under this profile
        for (Edge e : g.edges.values()) {
            if (!Set.of("handled-by", "consumed-by", "triggers").contains(e.kind)) continue;
            if (v.inactive.contains(e.to) && v.active.remove(e.from)) {
                v.inactive.add(e.from);
                v.why.put(e.from, "handler " + e.to + " inactive under " + profile);
            }
        }
        return v;
    }

    static Diff diff(Graph g, String profileA, String profileB) {
        Diff d = new Diff(view(g, profileA), view(g, profileB));
        Set<String> liveA = new TreeSet<>(d.a.active); liveA.addAll(d.a.unknown);
        Set<String> liveB = new TreeSet<>(d.b.active); liveB.addAll(d.b.unknown);
        for (String id : g.nodes.keySet()) {
            boolean inA = liveA.contains(id), inB = liveB.contains(id);
            if (inA && inB) d.both.add(id);
            else if (inA) d.onlyA.add(id);
            else if (inB) d.onlyB.add(id);
            else d.neither.add(id);
        }
        return d;
    }

    /** @Profile expression: names, !name, & / |, parentheses. The raw
     *  annotation args may be "dev", {"dev","test"} (OR) or an
     *  expression string; all are normalized before evaluating. */
    static Boolean evalProfileExpr(String raw, String profile) {
        List<String> strings = new ArrayList<>();
        Matcher m = Pattern.compile("\"([^\"]+)\"").matcher(raw);
        while (m.find()) strings.add(m.group(1));
        if (strings.isEmpty()) {
            String bare = raw.replaceAll("[{}\\s]", "");
            if (bare.isEmpty()) return null;
            strings.add(bare);
        }
        // {"dev","test"} is OR of the entries; a single entry may itself
        // be an expression like "dev & !prod"
        Boolean result = null;
        for (String s : strings) {
            Boolean one = evalExpr(s, profile);
            if (one == null) return null;
            result = result == null ? one : result || one;
        }
        return result;
    }

    static Boolean evalExpr(String expr, String profile) {
        int[] pos = {0};
        Boolean v = parseOr(expr, pos, profile);
        skipWs(expr, pos);
        return v == null || pos[0] < expr.length() ? null : v;
    }
    static void skipWs(String s, int[] pos) {
        while (pos[0] < s.length() && Character.isWhitespace(s.charAt(pos[0]))) pos[0]++;
    }
    static Boolean parseOr(String s, int[] pos, String profile) {
        Boolean left = parseAnd(s, pos, profile);
        while (left != null) {
            skipWs(s, pos);
            if (pos[0] < s.length() && s.charAt(pos[0]) == '|') {
                pos[0]++;
                Boolean right = parseAnd(s, pos, profile);
                if (right == null) return null;
                left = left || right;
            } else return left;
        }
        return null;
    }
    static Boolean parseAnd(String s, int[] pos, String profile) {
        Boolean left = parseUnary(s, pos, profile);
        while (left != null) {
            skipWs(s, pos);
            if (pos[0] < s.length() && s.charAt(pos[0]) == '&') {
                pos[0]++;
                Boolean right = parseUnary(s, pos, profile);
                if (right == null) return null;
                left = left && right;
            } else return left;
        }
        return null;
    }
    static Boolean parseUnary(String s, int[] pos, String profile) {
        skipWs(s, pos);
        if (pos[0] >= s.length()) return null;
        char c = s.charAt(pos[0]);
        if (c == '!') {
            pos[0]++;
            Boolean v = parseUnary(s, pos, profile);
            return v == null ? null : !v;
        }
        if (c == '(') {
            pos[0]++;
            Boolean v = parseOr(s, pos, profile);
            skipWs(s, pos);
            if (v == null || pos[0] >= s.length() || s.charAt(pos[0]) != ')') return null;
            pos[0]++;
            return v;
        }
        Matcher m = Pattern.compile("[\\w.-]+").matcher(s.substring(pos[0]));
        if (!m.lookingAt()) return null;
        pos[0] += m.end();
        return m.group().equals(profile);
    }

    /** @ConditionalOnProperty: name/value, prefix+name, havingValue,
     *  matchIfMissing. Spring semantics: without havingValue the
     *  property must exist and not be "false". */
    static Boolean evalConditional(String args, Map<String, String> props) {
        String prefix = annArg(args, "prefix");
        List<String> names = new ArrayList<>();
        String name = annArg(args, "name");
        String value = annArg(args, "value");
        if (name != null) names.addAll(stringList(name));
        if (value != null) names.addAll(stringList(value));
        if (names.isEmpty()) {
            // positional form: @ConditionalOnProperty("app.feature")
            Matcher m = Pattern.compile("^\\s*\"([^\"]+)\"").matcher(args);
            if (m.find()) names.add(m.group(1));
        }
        if (names.isEmpty()) return null;
        String having = annArg(args, "havingValue");
        String havingValue = having == null ? null : firstString(having);
        boolean matchIfMissing = args.replaceAll("\\s+", "").contains("matchIfMissing=true");
        for (String n : names) {
            String key = prefix == null ? n : firstString(prefix) + "." + n;
            String actual = props.get(key);
            if (actual == null) {
                if (!matchIfMissing) return false;
            } else if (havingValue != null) {
                if (!actual.equalsIgnoreCase(havingValue)) return false;
            } else if (actual.equalsIgnoreCase("false")) return false;
        }
        return true;
    }
    /** Raw value text of key=... in annotation args, or null. */
    static String annArg(String args, String key) {
        Matcher m = Pattern.compile("\\b" + key + "\\s*=\\s*").matcher(args);
        if (!m.find()) return null;
        int start = m.end();
        if (start >= args.length()) return null;
        char c = args.charAt(start);
        if (c == '"') {
            int end = args.indexOf('"', start + 1);
            return end < 0 ? null : args.substring(start, end + 1);
        }
        if (c == '{') {
            int end = Scanner.matchBrace(args, start);
            return args.substring(start, end + 1);
        }
        int end = start;
        while (end < args.length() && args.charAt(end) != ',' && args.charAt(end) != ')') end++;
        return args.substring(start, end).trim();
    }
    static String firstString(String raw) {
        Matcher m = Pattern.compile("\"([^\"]*)\"").matcher(raw);
        return m.find() ? m.group(1) : raw.trim();
    }
    static List<String> stringList(String raw) {
        List<String> out = new ArrayList<>();
        Matcher m = Pattern.compile("\"([^\"]+)\"").matcher(raw);
        while (m.find()) out.add(m.group(1));
        return out;
    }

    // ---------- rendering ----------

    static String renderView(Graph g, View v) {
        StringBuilder b = new StringBuilder();
        b.append("profile ").append(v.profile).append(": ")
         .append(v.active.size()).append(" active, ")
         .append(v.inactive.size()).append(" inactive, ")
         .append(v.unknown.size()).append(" unknown (kept active)\n");
        if (!v.inactive.isEmpty()) {
            b.append("inactive under ").append(v.profile).append(":\n");
            v.inactive.forEach(id -> b.append("  ").append(describe(g, id))
                .append(" — ").append(v.why.get(id)).append('\n'));
        }
        if (!v.unknown.isEmpty()) {
            b.append("unknown (kept active):\n");
            v.unknown.forEach(id -> b.append("  ").append(describe(g, id))
                .append(" — ").append(v.why.get(id)).append('\n'));
        }
        return b.toString();
    }

    static String renderDiff(Graph g, Diff d) {
        StringBuilder b = new StringBuilder();
        b.append("profile diff ").append(d.a.profile).append(" vs ").append(d.b.profile)
         .append(": ").append(d.both.size()).append(" in both, ")
         .append(d.onlyA.size()).append(" only ").append(d.a.profile).append(", ")
         .append(d.onlyB.size()).append(" only ").append(d.b.profile).append(", ")
         .append(d.neither.size()).append(" in neither\n");
        section(b, g, "only in " + d.a.profile, d.onlyA, d.b);
        section(b, g, "only in " + d.b.profile, d.onlyB, d.a);
        if (!d.neither.isEmpty()) {
            b.append("in neither (").append(d.neither.size()).append("):\n");
            d.neither.forEach(id -> b.append("  ").append(describe(g, id)).append('\n'));
        }
        Set<String> unknown = new TreeSet<>(d.a.unknown);
        unknown.addAll(d.b.unknown);
        if (!unknown.isEmpty()) {
            b.append("unknown, kept active in both views (").append(unknown.size()).append("):\n");
            unknown.forEach(id -> b.append("  ").append(describe(g, id)).append('\n'));
        }
        return b.toString();
    }
    static void section(StringBuilder b, Graph g, String title, Set<String> ids, View other) {
        if (ids.isEmpty()) return;
        b.append(title).append(" (").append(ids.size()).append("):\n");
        ids.forEach(id -> b.append("  ").append(describe(g, id))
            .append(other.why.containsKey(id) ? " — " + other.why.get(id) : "").append('\n'));
    }
    static String describe(Graph g, String id) {
        Node n = g.nodes.get(id);
        return n == null ? id : n.kind + " " + id;
    }
}

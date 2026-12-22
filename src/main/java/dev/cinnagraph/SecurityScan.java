package dev.cinnagraph;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;

/**
 * security-scan: a report-only sweep for the things reviewers keep
 * finding by hand — write endpoints with no auth annotation, MyBatis
 * ${} string splices, SQL built by string concatenation and handed to
 * JdbcTemplate/Statement, sensitive values going into logs, and
 * hardcoded secrets. It never prints a secret value, only where it
 * sits. Every finding carries a severity and the usual false-positive
 * reasons, because URL-level security rules, gateway auth and
 * identifier splices (ORDER BY ${col}) are invisible to a static scan.
 */
final class SecurityScan {
    record Finding(String category, String severity, String location,
                   String detail, String falsePositive) {}
    static final class Result {
        final List<Finding> findings = new ArrayList<>();
        int writeEndpoints, endpointsWithAuth, filesScanned;
        boolean securityConfig;
        long count(String cat) {
            return findings.stream().filter(f -> f.category().equals(cat)).count();
        }
        long countSev(String sev) {
            return findings.stream().filter(f -> f.severity().equals(sev)).count();
        }
    }

    static final Set<String> WRITE_VERBS = Set.of("POST", "PUT", "PATCH", "DELETE", "ANY");
    /** Paths that are public on purpose in most apps; still listed, at low. */
    static final Pattern PUBLIC_PATH = Pattern.compile(
        "(?i)/(login|logout|register|captcha|callback|notify|webhook|oauth|"
        + "auth|public|health|actuator)(/|$)");
    static final Pattern SUBST = Pattern.compile("\\$\\{([^}]{1,80})}");
    static final Pattern STATEMENT = Pattern.compile(
        "<(select|insert|update|delete)\\b[^>]*\\bid\\s*=\\s*\"([^\"]+)\"");
    static final Pattern LOG_CALL = Pattern.compile(
        "(?i)\\b(log|logger|LOG|LOGGER)\\s*\\.\\s*(trace|debug|info|warn|error)\\s*\\(");
    static final Pattern SENSITIVE = Pattern.compile(
        "(?i)(password|passwd|pwd|secret|api[-_]?key|access[-_]?token|refresh[-_]?token|"
        + "private[-_]?key|credential|id[-_]?card|bank[-_]?card)");
    static final Pattern SECRET_ASSIGN = Pattern.compile(
        "(?i)\\b([\\w.-]*(?:password|passwd|secret|api[-_]?key|access[-_]?token|"
        + "private[-_]?key)[\\w.-]*)\\s*[:=]\\s*\"([^\"]+)\"");
    static final Pattern SECRET_CONFIG = Pattern.compile(
        "(?i)^\\s*([\\w.-]*(?:password|passwd|secret|api[-_]?key|access[-_]?token|"
        + "private[-_]?key)[\\w.-]*)\\s*[:=]\\s*(\\S.*)$");
    static final Set<String> PLACEHOLDER = Set.of(
        "changeme", "change-me", "example", "test", "dummy", "xxx", "***",
        "password", "123456", "admin", "root", "null", "true", "false");

    static Result analyze(Graph g, Path root, Set<String> excludes) throws IOException {
        Result r = new Result();
        r.securityConfig = g.securityConfigPresent;
        unauthWriteEndpoints(g, r);
        scanFiles(root, excludes, r);
        Comparator<Finding> bySev = Comparator
            .comparingInt((Finding f) -> sevRank(f.severity()))
            .thenComparing(Finding::category).thenComparing(Finding::location);
        r.findings.sort(bySev);
        return r;
    }
    static int sevRank(String s) {
        return switch (s) { case "high" -> 0; case "medium" -> 1; default -> 2; };
    }

    static void unauthWriteEndpoints(Graph g, Result r) {
        List<Node> eps = g.nodes.values().stream()
            .filter(n -> n.kind.equals("endpoint"))
            .sorted(Comparator.comparing(n -> n.id)).toList();
        for (Node ep : eps) {
            String verb = ep.id.contains(" ") ? ep.id.substring(0, ep.id.indexOf(' ')) : "";
            if (!WRITE_VERBS.contains(verb)) continue;
            r.writeEndpoints++;
            String auth = ep.attrs.get("auth");
            String handler = ep.attrs.getOrDefault("handler", "?");
            String loc = ep.id + "  (" + handler + ")";
            if (auth != null && !auth.isBlank() && !auth.equals("PermitAll")) {
                r.endpointsWithAuth++;
                continue;
            }
            if ("PermitAll".equals(auth)) {
                r.findings.add(new Finding("unauth-write-endpoint", "medium", loc,
                    "write endpoint explicitly @PermitAll",
                    "may be a deliberate public endpoint (login, callback, webhook)"));
                continue;
            }
            String path = ep.id.substring(verb.length()).trim();
            String sev = PUBLIC_PATH.matcher(path).find() ? "low"
                : r.securityConfig ? "medium" : "high";
            r.findings.add(new Finding("unauth-write-endpoint", sev, loc,
                "write endpoint with no auth annotation on handler or controller"
                + (r.securityConfig
                    ? " (a security config exists, so URL rules may still cover it)"
                    : " (no security config found in the repo either)"),
                "URL-level rules in a security config, a gateway, or an "
                + "interceptor/filter may enforce auth where annotations do not"));
        }
    }

    static void scanFiles(Path root, Set<String> excludes, Result r) throws IOException {
        List<Path> files = new ArrayList<>();
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override public FileVisitResult visitFile(Path p,
                    java.nio.file.attribute.BasicFileAttributes attrs) {
                String rel = root.relativize(p).toString().replace('\\', '/');
                if (rel.contains("/src/test/") || rel.startsWith("src/test/")
                        || rel.contains("/target/") || rel.startsWith("target/")
                        || rel.contains("/build/") || rel.startsWith("build/")
                        || rel.contains("/.git/") || rel.contains("/node_modules/")
                        || Scanner.excluded(rel, excludes))
                    return FileVisitResult.CONTINUE;
                String n = p.getFileName().toString();
                if (n.endsWith(".java") || n.endsWith(".kt") || n.endsWith(".xml")
                        || n.matches("application(-[\\w]+)?\\.(yml|yaml|properties)"))
                    files.add(p);
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult visitFileFailed(Path p, IOException e) {
                return FileVisitResult.CONTINUE;
            }
        });
        files.sort(null);
        for (Path p : files) {
            String rel = root.relativize(p).toString().replace('\\', '/');
            List<String> lines;
            try {
                if (Files.size(p) > Scanner.MAX_FILE_BYTES) continue;
                lines = Files.readAllLines(p);
            } catch (IOException | RuntimeException e) { continue; }
            r.filesScanned++;
            String name = p.getFileName().toString();
            if (name.endsWith(".xml")) scanXml(rel, lines, r);
            else if (name.endsWith(".java") || name.endsWith(".kt")) scanCode(rel, lines, r);
            else scanConfig(rel, lines, r);
        }
    }

    static void scanXml(String rel, List<String> lines, Result r) {
        // only MyBatis mapper XML: pom.xml and friends use ${} for
        // build properties, which is not a SQL splice
        if (lines.stream().noneMatch(l -> l.contains("<mapper"))) return;
        String statement = null;
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            Matcher sm = STATEMENT.matcher(line);
            if (sm.find()) statement = sm.group(2);
            Matcher m = SUBST.matcher(line);
            while (m.find()) {
                String before = line.substring(0, m.start()).toLowerCase(Locale.ROOT);
                boolean identifier = before.matches(".*\\b(order\\s+by|group\\s+by|limit)\\b[^=<>']*$");
                r.findings.add(new Finding("sql-substitution",
                    identifier ? "medium" : "high",
                    rel + ":" + (i + 1),
                    "MyBatis ${" + m.group(1).trim() + "} string splice"
                    + (statement == null ? "" : " in statement " + statement)
                    + (identifier ? " (identifier position)" : " (value position)"),
                    identifier
                        ? "identifier splices cannot use #{}; safe only if the value "
                          + "comes from a fixed whitelist, never from request input"
                        : "safe only if the spliced value is server-generated or "
                          + "whitelisted; request input here is SQL injection"));
            }
        }
    }

    // ---------- SQL built by concatenation ----------
    // A string literal that looks like (a fragment of) SQL.
    static final Pattern SQL_LITERAL = Pattern.compile(
        "(?i)\"[^\"]*\\b(select|insert\\s+into|update|delete\\s+from|where|"
        + "from|join|order\\s+by|group\\s+by|having|union)\\b[^\"]*\"");
    // Calls that execute SQL. The generic names (execute/update) only
    // count on a JDBC-ish receiver; the specific ones count anywhere.
    static final Pattern SQL_SINK = Pattern.compile(
        "(?i)(\\w+)\\s*\\.\\s*(query|queryForObject|queryForList|queryForMap|"
        + "queryForRowSet|queryForStream|batchUpdate|executeQuery|executeUpdate|"
        + "executeLargeUpdate|addBatch|prepareStatement|prepareCall|"
        + "createQuery|createNativeQuery|createSQLQuery|update|execute)\\s*\\(");
    static final Set<String> GENERIC_SINKS = Set.of("update", "execute", "query");
    static final Pattern JDBC_RECEIVER = Pattern.compile(
        "(?i).*(jdbc|template|statement|stmt|connection|conn|entitymanager|"
        + "session|^em$).*");
    static final Pattern ASSIGN = Pattern.compile(
        "(?i)(?:String|var|val)\\s+(\\w+)\\s*=\\s*(.+)|(?<![\\w.])(\\w+)\\s*\\+?=\\s*(.+)");
    static final Pattern BUILDER_INIT = Pattern.compile(
        "(?i)(\\w+)\\s*=\\s*new\\s+String(?:Builder|Buffer)\\s*\\((.*)\\)");
    static final Pattern APPEND = Pattern.compile(
        "(?i)(\\w+)\\s*\\.\\s*append\\s*\\((.*)\\)");
    static final Pattern FORMAT_CALL = Pattern.compile(
        "(?i)(String|MessageFormat)\\s*\\.\\s*format\\s*\\(");
    // Kotlin string template inside a SQL literal: "... $name ..." / "${expr}"
    static final Pattern KT_TEMPLATE = Pattern.compile(
        "(?i)\"[^\"]*\\b(select|insert\\s+into|update|delete\\s+from|where|from)\\b"
        + "[^\"]*\\$(\\{|\\w)");

    /** True when expr joins a SQL literal to something that is not a
     *  literal or a compile-time constant (ALL_CAPS name). */
    static boolean sqlConcat(String expr) {
        if (!SQL_LITERAL.matcher(expr).find()) return false;
        if (FORMAT_CALL.matcher(expr).find()) return true;
        // split on top-level-ish '+': good enough for a report-only scan
        String[] parts = expr.split("\\+");
        if (parts.length < 2) return false;
        boolean hasSql = false, hasVar = false;
        for (String p : parts) {
            String t = p.trim();
            if (SQL_LITERAL.matcher(t).find()) hasSql = true;
            else if (t.startsWith("\"") || t.matches("[\\d._]+[lLfFdD]?")
                    || t.matches("(\\w+\\.)*[A-Z][A-Z0-9_]*")
                    || t.isEmpty() || t.equals(")")) { /* literal/constant */ }
            else if (t.matches(".*[A-Za-z_]\\w*.*")) hasVar = true;
        }
        return hasSql && hasVar;
    }

    static void scanSqlConcat(String rel, List<String> lines, Result r) {
        // join physical lines into statements (up to ';', max 8 lines)
        record Stmt(int line, String text) {}
        List<Stmt> stmts = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        int start = -1;
        for (int i = 0; i < lines.size(); i++) {
            String t = lines.get(i).trim();
            if (t.startsWith("//") || t.startsWith("*") || t.isEmpty()) continue;
            if (start < 0) start = i + 1;
            if (cur.length() > 0) cur.append(' ');
            cur.append(t);
            if (t.contains(";") || i - start >= 8 || cur.length() > 4000) {
                stmts.add(new Stmt(start, cur.toString()));
                cur.setLength(0); start = -1;
            }
        }
        if (cur.length() > 0) stmts.add(new Stmt(start, cur.toString()));

        Map<String, Integer> tainted = new HashMap<>();   // var -> built-at line
        Set<String> sqlBuilders = new HashSet<>();
        for (Stmt st : stmts) {
            String s = st.text();
            Matcher bi = BUILDER_INIT.matcher(s);
            if (bi.find() && SQL_LITERAL.matcher(bi.group(2)).find())
                sqlBuilders.add(bi.group(1));
            Matcher ap = APPEND.matcher(s);
            if (ap.find() && sqlBuilders.contains(ap.group(1))) {
                String arg = ap.group(2).trim();
                if (!arg.startsWith("\"") && !arg.matches("(\\w+\\.)*[A-Z][A-Z0-9_]*"))
                    tainted.putIfAbsent(ap.group(1), st.line());
            }
            Matcher as = ASSIGN.matcher(s);
            if (as.find()) {
                String var = as.group(1) != null ? as.group(1) : as.group(3);
                String rhs = as.group(1) != null ? as.group(2) : as.group(4);
                if (var != null && rhs != null && sqlConcat(rhs))
                    tainted.putIfAbsent(var, st.line());
            }
            Matcher sink = SQL_SINK.matcher(s);
            if (!sink.find()) continue;
            String receiver = sink.group(1), method = sink.group(2);
            if (GENERIC_SINKS.contains(method.toLowerCase(Locale.ROOT))
                    && !JDBC_RECEIVER.matcher(receiver).matches()
                    && !SQL_LITERAL.matcher(s).find())
                continue;
            String args = s.substring(sink.end());
            String how = null;
            if (sqlConcat(args)) how = "SQL string concatenated inline";
            else if (KT_TEMPLATE.matcher(args).find())
                how = "SQL string template interpolates a value";
            else {
                for (var e : tainted.entrySet())
                    if (Pattern.compile("\\b" + Pattern.quote(e.getKey()) + "\\b")
                            .matcher(args).find()) {
                        how = "SQL built by concatenation at line " + e.getValue()
                            + " reaches " + receiver + "." + method + "()";
                        break;
                    }
            }
            if (how != null)
                r.findings.add(new Finding("sql-concatenation", "high",
                    rel + ":" + st.line(),
                    how + " — use ? placeholders / named parameters instead",
                    "safe only if every concatenated value is server-generated "
                    + "or from a fixed whitelist (e.g. a sort column); request "
                    + "input here is SQL injection"));
        }
    }

    static void scanCode(String rel, List<String> lines, Result r) {
        scanSqlConcat(rel, lines, r);
        boolean mapperLike = lines.stream().anyMatch(l -> l.contains("@Mapper")
            || l.contains("@Select") || l.contains("@Insert")
            || l.contains("@Update") || l.contains("@Delete"));
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            String trimmed = line.trim();
            if (trimmed.startsWith("//") || trimmed.startsWith("*")) continue;
            if (mapperLike) {
                Matcher m = SUBST.matcher(line);
                while (m.find())
                    r.findings.add(new Finding("sql-substitution", "high",
                        rel + ":" + (i + 1),
                        "MyBatis ${" + m.group(1).trim() + "} string splice in annotation SQL",
                        "safe only if the spliced value is server-generated or "
                        + "whitelisted; request input here is SQL injection"));
            }
            Matcher log = LOG_CALL.matcher(line);
            if (log.find()) {
                Matcher s = SENSITIVE.matcher(line);
                String lower = line.toLowerCase(Locale.ROOT);
                if (s.find() && !lower.contains("mask") && !lower.contains("redact")
                        && !line.contains("***"))
                    r.findings.add(new Finding("sensitive-log",
                        log.group(2).equalsIgnoreCase("debug")
                            || log.group(2).equalsIgnoreCase("trace") ? "low" : "medium",
                        rel + ":" + (i + 1),
                        "log call mentions '" + s.group(1) + "'",
                        "may log only a masked value, a length, or a boolean "
                        + "check result rather than the secret itself"));
            }
            Matcher sec = SECRET_ASSIGN.matcher(line);
            if (sec.find() && !line.contains("@Value")) {
                String value = sec.group(2);
                if (isRealSecret(value))
                    r.findings.add(new Finding("hardcoded-secret", "high",
                        rel + ":" + (i + 1),
                        "hardcoded value assigned to '" + sec.group(1)
                        + "' (value not shown)",
                        "may be a test fixture, a public identifier, or a "
                        + "deliberate dummy; rotate it if it was ever real"));
            }
        }
    }

    static void scanConfig(String rel, List<String> lines, Result r) {
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.trim().startsWith("#")) continue;
            Matcher m = SECRET_CONFIG.matcher(line);
            if (!m.find()) continue;
            String value = m.group(2).trim().replaceAll("^[\"']|[\"']$", "");
            if (isRealSecret(value))
                r.findings.add(new Finding("hardcoded-secret", "high",
                    rel + ":" + (i + 1),
                    "plaintext value for '" + m.group(1) + "' in config (value not shown)",
                    "may be a local-dev default; production values belong in "
                    + "environment variables or a secret manager"));
        }
    }

    /** A literal worth flagging: long enough, not a placeholder, not an
     *  env/config reference, not an obvious dummy. */
    static boolean isRealSecret(String value) {
        if (value == null) return false;
        String v = value.trim();
        if (v.length() < 6) return false;
        if (v.contains("${") || v.contains("#{") || v.startsWith("env:")
                || v.contains("System.getenv")) return false;
        String lower = v.toLowerCase(Locale.ROOT);
        if (PLACEHOLDER.contains(lower)) return false;
        if (lower.contains("example") || lower.contains("changeme")
                || lower.contains("your-") || lower.contains("xxxx")) return false;
        return true;
    }

    // ---------- rendering ----------

    static String summary(Result r) {
        return r.findings.size() + " findings (" + r.countSev("high") + " high, "
            + r.countSev("medium") + " medium, " + r.countSev("low") + " low): "
            + r.count("unauth-write-endpoint") + " unauthenticated write endpoints of "
            + r.writeEndpoints + " (" + r.endpointsWithAuth + " carry an auth annotation), "
            + r.count("sql-substitution") + " ${} SQL splices, "
            + r.count("sql-concatenation") + " concatenated SQL, "
            + r.count("sensitive-log") + " sensitive log calls, "
            + r.count("hardcoded-secret") + " hardcoded secrets; "
            + r.filesScanned + " files scanned";
    }

    static String renderText(Result r) {
        StringBuilder b = new StringBuilder();
        b.append("security-scan report (report only): ").append(summary(r)).append('\n');
        String cat = null;
        for (Finding f : r.findings) {
            if (!f.category().equals(cat)) {
                cat = f.category();
                b.append(cat).append(" (").append(r.count(cat)).append("):\n");
            }
            b.append("  [").append(f.severity()).append("] ").append(f.location())
             .append(" — ").append(f.detail()).append('\n');
        }
        if (!r.findings.isEmpty())
            b.append("note: each finding lists why it might be a false positive "
                + "in --format markdown/json output.\n");
        return b.toString();
    }

    static String renderMarkdown(Result r) {
        StringBuilder b = new StringBuilder();
        b.append("## Cinnagraph security-scan report\n\n");
        b.append("Report only. **").append(summary(r)).append(".**\n");
        String cat = null;
        for (Finding f : r.findings) {
            if (!f.category().equals(cat)) {
                cat = f.category();
                b.append("\n### ").append(cat).append(" (").append(r.count(cat)).append(")\n\n");
                b.append("| Severity | Location | Finding | Why it might be wrong |\n")
                 .append("|---|---|---|---|\n");
            }
            b.append("| ").append(f.severity()).append(" | `").append(f.location())
             .append("` | ").append(f.detail()).append(" | ")
             .append(f.falsePositive()).append(" |\n");
        }
        b.append("\n_Generated by `cinnagraph security-scan`. Secret values are never printed._\n");
        return b.toString();
    }

    static String renderJson(Result r) {
        StringBuilder b = new StringBuilder();
        b.append("{\"summary\": {\"findings\": ").append(r.findings.size())
         .append(", \"high\": ").append(r.countSev("high"))
         .append(", \"medium\": ").append(r.countSev("medium"))
         .append(", \"low\": ").append(r.countSev("low"))
         .append(", \"writeEndpoints\": ").append(r.writeEndpoints)
         .append(", \"endpointsWithAuth\": ").append(r.endpointsWithAuth)
         .append(", \"securityConfig\": ").append(r.securityConfig)
         .append(", \"filesScanned\": ").append(r.filesScanned)
         .append("}, \"findings\": [");
        for (int i = 0; i < r.findings.size(); i++) {
            if (i > 0) b.append(", ");
            Finding f = r.findings.get(i);
            b.append("{\"category\": \"").append(f.category())
             .append("\", \"severity\": \"").append(f.severity())
             .append("\", \"location\": \"").append(Json.esc(f.location()))
             .append("\", \"detail\": \"").append(Json.esc(f.detail()))
             .append("\", \"falsePositive\": \"").append(Json.esc(f.falsePositive()))
             .append("\"}");
        }
        return b.append("]}\n").toString();
    }
}

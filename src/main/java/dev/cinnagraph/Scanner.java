package dev.cinnagraph;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;

/**
 * Tolerant, dependency-free static scanner for Spring projects.
 * It is deliberately honest about confidence: anything resolved through
 * constants it cannot see, ambiguous simple names, or string-built SQL
 * is marked medium/low instead of being presented as fact.
 */
final class Scanner {
    record Ann(String name, String args) {}
    record Method(String name, List<Ann> anns, String params, String body, String returnType) {
        int arity() { return Scanner.params(params).size(); }
        /** Method identity used on edges: name/arity, so overloads stay distinct. */
        String key() { return name + "/" + arity(); }
    }
    record Field(String name, String type, List<Ann> anns) {}

    static final class TypeInfo {
        String pkg = "", simple = "", fqn = "", file = "", kind = "component";
        List<Ann> anns = List.of();
        Map<String, String> imports = new HashMap<>();
        List<Method> methods = new ArrayList<>();
        List<Field> fields = new ArrayList<>();
        Map<String, String> constants = new HashMap<>();
        List<String> superTypes = new ArrayList<>();      // simple names from extends/implements
        Map<String, String> superGenerics = new HashMap<>(); // super simple name -> first type arg
        String declKind = "class";
        boolean stereotyped;
        boolean kotlin;
    }

    /** Files larger than this are skipped with a warning: a single source
     *  file this big is generated or malformed, and regex scanning it
     *  risks quadratic blow-ups on adversarial input. */
    static final long MAX_FILE_BYTES = 4L * 1024 * 1024;

    final Graph g = new Graph();
    final Map<String, TypeInfo> byFqn = new LinkedHashMap<>();
    final Map<String, List<TypeInfo>> bySimple = new HashMap<>();
    final Map<String, String> globalConstants = new HashMap<>(); // ClassName.CONST -> value
    final Map<String, String> properties = new HashMap<>();      // application.yml/properties, flattened
    final Set<String> profiles = new TreeSet<>();
    String curProfile; // profile of the config file being parsed, null = base
    final Set<String> routerClasses = new TreeSet<>();

    Graph scan(Path root) throws IOException { return scan(root, Set.of()); }

    Graph scan(Path root, Set<String> excludes) throws IOException {
        long t0 = System.nanoTime();
        List<Path> javaFiles = new ArrayList<>(), kotlinFiles = new ArrayList<>(),
            xmlFiles = new ArrayList<>(), cfgFiles = new ArrayList<>();
        // walkFileTree (no FOLLOW_LINKS): symlink loops are never descended,
        // unreadable directories degrade to a warning instead of aborting.
        Set<Path> seenReal = new HashSet<>();
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override public FileVisitResult visitFile(Path p, java.nio.file.attribute.BasicFileAttributes attrs) {
                String rel = root.relativize(p).toString().replace('\\', '/');
                if (rel.contains("/src/test/") || rel.startsWith("src/test/")
                    || rel.contains("/target/") || rel.startsWith("target/") || rel.contains("/build/") || rel.startsWith("build/")
                    || rel.contains("/.git/") || rel.contains("/node_modules/")) return FileVisitResult.CONTINUE;
                if (excluded(rel, excludes)) return FileVisitResult.CONTINUE;
                String n = p.getFileName().toString();
                List<Path> bucket = n.endsWith(".java") ? javaFiles
                    : n.endsWith(".kt") ? kotlinFiles
                    : n.endsWith(".xml") ? xmlFiles
                    : n.matches("application(-[\\w]+)?\\.(yml|yaml|properties)") ? cfgFiles : null;
                if (bucket == null || !Files.isRegularFile(p)) return FileVisitResult.CONTINUE;
                try {
                    if (!seenReal.add(p.toRealPath())) return FileVisitResult.CONTINUE; // symlink alias
                    if (Files.size(p) > MAX_FILE_BYTES) {
                        g.warnings.add("skipped oversized file (>" + (MAX_FILE_BYTES / 1024 / 1024)
                            + "MB, generated or malformed?): " + rel);
                        return FileVisitResult.CONTINUE;
                    }
                } catch (IOException e) {
                    g.warnings.add("unreadable: " + rel);
                    return FileVisitResult.CONTINUE;
                }
                bucket.add(p);
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult visitFileFailed(Path p, IOException e) {
                g.warnings.add("unreadable: " + root.relativize(p));
                return FileVisitResult.CONTINUE;
            }
        });
        javaFiles.sort(null); kotlinFiles.sort(null); xmlFiles.sort(null); cfgFiles.sort(null);
        for (Path p : cfgFiles) guarded(root, p, () -> parseConfig(root, p));
        for (Path p : javaFiles) guarded(root, p, () -> parseJava(root, p));
        for (Path p : kotlinFiles) guarded(root, p, () -> parseKotlin(root, p));
        for (TypeInfo t : byFqn.values())
            t.constants.forEach((k, v) -> globalConstants.put(t.simple + "." + k, v));
        markMapperXmlTypes(xmlFiles);
        propagateInterfaces();
        for (TypeInfo t : byFqn.values()) if (t.stereotyped) guardedType(t, () -> emitType(t));
        for (TypeInfo t : byFqn.values()) if (t.stereotyped) guardedType(t, () -> emitRelations(t));
        emitInterfaceEdges();
        AopReflection.emit(this);
        for (Path p : xmlFiles) guarded(root, p, () -> parseMapperXml(root, p));
        if (!routerClasses.isEmpty())
            g.warnings.add("functional WebFlux routes in " + routerClasses.size()
                + " classes: paths may be relative to a group prefix (medium confidence)");
        // warnings: dedupe, keep order
        List<String> dedup = new ArrayList<>(new LinkedHashSet<>(g.warnings));
        g.warnings.clear(); g.warnings.addAll(dedup);
        g.profiles.addAll(profiles);
        g.filesScanned = javaFiles.size() + kotlinFiles.size() + xmlFiles.size() + cfgFiles.size();
        g.scanMillis = (System.nanoTime() - t0) / 1_000_000;
        return g;
    }

    /** Adversarial input must degrade to a warning, never abort the scan. */
    void guarded(Path root, Path p, Runnable r) {
        try { r.run(); }
        catch (RuntimeException | StackOverflowError e) {
            g.warnings.add("skipped malformed file: " + root.relativize(p)
                + " (" + e.getClass().getSimpleName() + ")");
        }
    }
    void guardedType(TypeInfo t, Runnable r) {
        try { r.run(); }
        catch (RuntimeException | StackOverflowError e) {
            g.warnings.add("skipped malformed type: " + t.fqn
                + " (" + e.getClass().getSimpleName() + ")");
        }
    }

    /** --exclude entry matches a path segment ("generated") or a relative prefix ("mod-a/src"). */
    static boolean excluded(String rel, Set<String> excludes) {
        for (String ex : excludes) {
            String e = ex.replace('\\', '/').replaceAll("^/+|/+$", "");
            if (e.isEmpty()) continue;
            if (rel.equals(e) || rel.startsWith(e + "/") || rel.contains("/" + e + "/")) return true;
        }
        return false;
    }

    // ---------- Java parsing ----------

    void parseJava(Path root, Path p) {
        String src;
        try { src = Files.readString(p); }
        catch (IOException e) { g.warnings.add("unreadable: " + root.relativize(p)); return; }
        String code = stripComments(src);
        String pkg = firstGroup(code, Pattern.compile("\\bpackage\\s+([\\w.]+)\\s*;"), "");
        Map<String, String> imports = new HashMap<>();
        Matcher im = Pattern.compile("\\bimport\\s+(?:static\\s+)?([\\w.*]+)\\s*;").matcher(code);
        while (im.find()) {
            String f = im.group(1);
            imports.put(f.substring(f.lastIndexOf('.') + 1), f);
        }
        Matcher tm = Pattern.compile("\\b(class|interface|enum|record)\\s+(\\w+)").matcher(code);
        int boundary = 0, scanPos = 0; boolean scanStr = false;
        while (tm.find()) {
            int brace = -1, paren = 0; boolean inStr = false;
            for (int i = tm.end(); i < code.length(); i++) {
                char c = code.charAt(i);
                if (inStr) { if (c == '"' && code.charAt(i - 1) != '\\') inStr = false; }
                else if (c == '"') inStr = true;
                else if (c == '(') paren++;
                else if (c == ')') paren--;
                else if (c == '{' && paren == 0) { brace = i; break; }
                else if (c == ';' && paren == 0) break;
            }
            if (brace < 0) continue;
            // annotations live between previous ; or } (outside strings) and the type keyword;
            // boundary tracked incrementally since type matches are in file order
            for (int i = scanPos; i < tm.start(); i++) {
                char c = code.charAt(i);
                if (scanStr) { if (c == '"' && code.charAt(i - 1) != '\\') scanStr = false; }
                else if (c == '"') scanStr = true;
                else if (c == ';' || c == '}') boundary = i + 1;
            }
            scanPos = tm.start();
            int from = boundary;
            String header = code.substring(from, brace);
            // nested types: only take top-level-ish (skip if inside another type body we already captured)
            TypeInfo t = new TypeInfo();
            t.pkg = pkg; t.simple = tm.group(2);
            t.fqn = pkg.isEmpty() ? t.simple : pkg + "." + t.simple;
            if (byFqn.containsKey(t.fqn)) continue;
            t.file = root.relativize(p).toString();
            t.imports = imports;
            t.declKind = tm.group(1);
            t.anns = annotations(header);
            parseSuperTypes(t, header);
            int end = matchBrace(code, brace);
            String body = code.substring(brace + 1, Math.max(brace + 1, end));
            parseMembers(t, body);
            classify(t);
            byFqn.put(t.fqn, t);
            bySimple.computeIfAbsent(t.simple, k -> new ArrayList<>()).add(t);
        }
    }

    // ---------- Kotlin parsing (regex-level, medium confidence) ----------

    /** Kotlin Spring support is deliberately basic: stereotyped classes,
     *  primary-constructor injection, annotated handler/service functions
     *  and literal routes. Nodes are marked language=kotlin, confidence
     *  medium. Anything fancier (coRouter DSL, delegates, extension
     *  functions) degrades to a warning instead of a guessed edge. */
    void parseKotlin(Path root, Path p) {
        String src;
        try { src = Files.readString(p); }
        catch (IOException e) { g.warnings.add("unreadable: " + root.relativize(p)); return; }
        String code = stripComments(src);
        String pkg = firstGroup(code, Pattern.compile("(?m)^\\s*package\\s+([\\w.]+)"), "");
        Map<String, String> imports = new HashMap<>();
        Matcher im = Pattern.compile("(?m)^\\s*import\\s+([\\w.*]+)(?:\\s+as\\s+(\\w+))?").matcher(code);
        while (im.find())
            imports.put(im.group(2) != null ? im.group(2)
                : im.group(1).substring(im.group(1).lastIndexOf('.') + 1), im.group(1));
        Map<String, String> fileConstants = new HashMap<>();
        Matcher cm = Pattern.compile("\\bconst\\s+val\\s+(\\w+)\\s*(?::\\s*String)?\\s*=\\s*\"([^\"]*)\"").matcher(code);
        while (cm.find()) fileConstants.put(cm.group(1), cm.group(2));
        if (code.contains("coRouter") || code.contains("RouterFunctions.route"))
            g.warnings.add("Kotlin functional routes not extracted (regex-level support): "
                + root.relativize(p));
        Matcher tm = Pattern.compile(
            "(?m)^[ \\t]*((?:@[\\w.]+(?:\\((?:[^()\"]|\"[^\"]*\")*\\))?[ \\t]*\\n?[ \\t]*)*)"
            + "(?:public\\s+|private\\s+|internal\\s+|protected\\s+|open\\s+|abstract\\s+|final\\s+"
            + "|sealed\\s+|data\\s+|value\\s+|inner\\s+)*"
            + "(class|interface|object)\\s+(\\w+)").matcher(code);
        int found = 0;
        while (tm.find()) {
            TypeInfo t = new TypeInfo();
            t.kotlin = true;
            t.pkg = pkg; t.simple = tm.group(3);
            t.fqn = pkg.isEmpty() ? t.simple : pkg + "." + t.simple;
            if (byFqn.containsKey(t.fqn)) continue;
            t.file = root.relativize(p).toString();
            t.imports = imports;
            t.declKind = tm.group(2).equals("interface") ? "interface" : "class";
            t.anns = annotations(tm.group(1));
            t.constants.putAll(fileConstants);
            int pos = tm.end();
            // primary constructor: class Foo(private val svc: Svc, ...)
            int probe = pos;
            while (probe < code.length() && Character.isWhitespace(code.charAt(probe))) probe++;
            if (probe < code.length() && code.charAt(probe) == '(') {
                int end = matchParen(code, probe);
                for (String seg : splitParams(code.substring(probe + 1, Math.max(probe + 1, end)))) {
                    Matcher fm = Pattern.compile(
                        "((?:@\\w+(?:\\((?:[^()\"]|\"[^\"]*\")*\\))?\\s*)*)(?:private\\s+|protected\\s+|internal\\s+|public\\s+|open\\s+|override\\s+|lateinit\\s+)*"
                        + "(val|var)\\s+(\\w+)\\s*:\\s*([\\w.<>, ?]+)").matcher(seg.trim());
                    if (fm.find()) {
                        List<Ann> anns = new ArrayList<>(annotations(fm.group(1)));
                        anns.add(new Ann("Autowired", "")); // constructor injection
                        t.fields.add(new Field(fm.group(3), simpleType(fm.group(4).trim()), anns));
                    }
                }
                pos = end + 1;
            }
            // supertypes + body brace: scan header at paren depth 0
            int brace = -1, paren = 0;
            StringBuilder header = new StringBuilder();
            for (int i = pos; i < code.length() && i < pos + 4000; i++) {
                char c = code.charAt(i);
                if (c == '(') paren++;
                else if (c == ')') paren--;
                else if (c == '{' && paren == 0) { brace = i; break; }
                else if (c == '\n' && paren == 0 && header.toString().contains(":")
                        && !header.toString().stripTrailing().endsWith(",")
                        && !header.toString().stripTrailing().endsWith(":")) {
                    // header ended without a body (e.g. data class): stop
                    String rest = code.substring(i + 1, Math.min(code.length(), i + 80)).stripLeading();
                    if (rest.startsWith("@") || rest.startsWith("class ") || rest.startsWith("fun ")
                            || rest.startsWith("val ") || rest.startsWith("var ") || rest.isEmpty())
                        break;
                }
                header.append(c);
            }
            String sup = header.toString().trim();
            if (sup.startsWith(":")) {
                for (String part : splitTop(sup.substring(1))) {
                    Matcher gm = Pattern.compile("^\\s*([\\w.]+)\\s*(?:<\\s*([\\w.]+))?").matcher(part);
                    if (gm.find()) {
                        String name = simpleType(gm.group(1));
                        if (!Set.of("by", "where").contains(name)) {
                            t.superTypes.add(name);
                            if (gm.group(2) != null) t.superGenerics.put(name, simpleType(gm.group(2)));
                        }
                    }
                }
            }
            String body = "";
            if (brace >= 0) {
                int end = matchBrace(code, brace);
                body = code.substring(brace + 1, Math.max(brace + 1, end));
            }
            parseKotlinMembers(t, body);
            classify(t);
            byFqn.put(t.fqn, t);
            bySimple.computeIfAbsent(t.simple, k -> new ArrayList<>()).add(t);
            found++;
        }
        if (found == 0 && Pattern.compile(
                "@(RestController|Controller|Service|Repository|Component|Configuration)\\b")
                .matcher(code).find())
            g.warnings.add("Kotlin file with Spring annotations not parsed (regex-level support): "
                + root.relativize(p));
    }

    void parseKotlinMembers(TypeInfo t, String body) {
        // functions first; remember body ranges so locals are not read as fields
        List<int[]> methodRanges = new ArrayList<>();
        Matcher fm = Pattern.compile(
            "((?:@[\\w.]+(?:\\((?:[^()\"]|\"[^\"]*\")*\\))?\\s*)*)"
            + "(?:public\\s+|private\\s+|protected\\s+|internal\\s+|open\\s+|abstract\\s+|final\\s+"
            + "|override\\s+|suspend\\s+|inline\\s+|operator\\s+|infix\\s+|tailrec\\s+)*"
            + "fun\\s+(?:<[^>]+>\\s*)?(?:[\\w.]+\\.)?(\\w+)\\s*\\(").matcher(body);
        while (fm.find()) {
            int open = fm.end() - 1;
            int close = matchParen(body, open);
            String rawParams = body.substring(open + 1, Math.max(open + 1, close));
            int pos = close + 1;
            String ret = "";
            Matcher rm = Pattern.compile("^\\s*:\\s*([\\w.<>, ?]+)").matcher(body.substring(pos));
            if (rm.find()) { ret = simpleType(rm.group(1).trim()); pos += rm.end(); }
            while (pos < body.length() && Character.isWhitespace(body.charAt(pos))) pos++;
            String mbody = "";
            if (pos < body.length() && body.charAt(pos) == '{') {
                int end = matchBrace(body, pos);
                mbody = body.substring(pos + 1, Math.max(pos + 1, end));
                methodRanges.add(new int[]{pos, end});
            } else if (pos < body.length() && body.charAt(pos) == '=') {
                int eol = body.indexOf('\n', pos);
                mbody = body.substring(pos + 1, eol < 0 ? body.length() : eol);
                methodRanges.add(new int[]{pos, eol < 0 ? body.length() : eol});
            }
            t.methods.add(new Method(fm.group(2), annotations(fm.group(1)),
                kotlinParams(rawParams), mbody, ret));
        }
        char[] blanked = body.toCharArray();
        for (int[] r : methodRanges)
            for (int i = r[0]; i < Math.min(r[1] + 1, blanked.length); i++)
                if (blanked[i] != '\n') blanked[i] = ' ';
        String members = new String(blanked);
        Matcher pm = Pattern.compile(
            "((?:@\\w+(?:\\((?:[^()\"]|\"[^\"]*\")*\\))?\\s*)*)(?:private\\s+|protected\\s+|internal\\s+|public\\s+|open\\s+|override\\s+|lateinit\\s+)*"
            + "(?:val|var)\\s+(\\w+)\\s*:\\s*([\\w.<>, ?]+)").matcher(members);
        while (pm.find()) {
            String name = pm.group(2);
            if (t.fields.stream().anyMatch(f -> f.name().equals(name))) continue;
            t.fields.add(new Field(name, simpleType(pm.group(3).trim()), annotations(pm.group(1))));
        }
    }

    /** " @PathVariable id: Long, q: String = \"x\" " -> "@PathVariable Long id, String q" */
    static String kotlinParams(String raw) {
        List<String> out = new ArrayList<>();
        for (String seg : splitParams(raw)) {
            String s = seg.trim();
            if (s.isBlank()) continue;
            String anns = "";
            Matcher am = Pattern.compile("^((?:@\\w+(?:\\((?:[^()\"]|\"[^\"]*\")*\\))?\\s*)+)").matcher(s);
            if (am.find()) { anns = am.group(1).trim() + " "; s = s.substring(am.end()).trim(); }
            s = s.replaceFirst("^(val|var)\\s+", "");
            int eq = indexTopLevel(s, '=');
            if (eq >= 0) s = s.substring(0, eq).trim();
            int colon = s.indexOf(':');
            if (colon < 0) { out.add(anns + "Any " + s); continue; }
            String name = s.substring(0, colon).trim();
            String type = s.substring(colon + 1).trim().replace("?", "");
            out.add(anns + type + " " + name);
        }
        return String.join(", ", out);
    }
    static int indexTopLevel(String s, char target) {
        int depth = 0; boolean inStr = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"') inStr = !inStr;
            else if (!inStr && (c == '(' || c == '<' || c == '[')) depth++;
            else if (!inStr && (c == ')' || c == '>' || c == ']')) depth--;
            else if (c == target && !inStr && depth == 0) return i;
        }
        return -1;
    }

    void classify(TypeInfo t) {
        Map<String, String> stereo = Map.ofEntries(
            Map.entry("RestController", "controller"),
            Map.entry("Controller", "controller"),
            Map.entry("Service", "service"),
            Map.entry("Repository", "repository"),
            Map.entry("Component", "component"),
            Map.entry("Configuration", "config"),
            Map.entry("AutoConfiguration", "config"),
            Map.entry("ConfigurationProperties", "config"),
            Map.entry("Aspect", "component"),
            Map.entry("ControllerAdvice", "component"),
            Map.entry("RestControllerAdvice", "component"),
            Map.entry("Entity", "entity"),
            Map.entry("TableName", "entity"),
            Map.entry("Mapper", "mapper"),
            Map.entry("FeignClient", "feign"),
            Map.entry("DubboService", "service"));
        for (Ann a : t.anns) if (stereo.containsKey(a.name())) {
            t.kind = stereo.get(a.name()); t.stereotyped = true; return;
        }
        // legacy Dubbo @Service (org.apache.dubbo.config.annotation.Service)
        boolean dubboImport = t.imports.values().stream().anyMatch(v -> v.contains("dubbo"));
        if (dubboImport && t.anns.stream().anyMatch(a -> a.name().equals("Service"))) {
            t.kind = "service"; t.stereotyped = true; return;
        }
        for (String sup : t.superTypes) {
            if (Set.of("Repository", "JpaRepository", "CrudRepository", "PagingAndSortingRepository",
                    "MongoRepository", "ReactiveCrudRepository").contains(sup)) {
                t.kind = "repository"; t.stereotyped = true; return;
            }
            if (sup.equals("BaseMapper") || sup.equals("IService")) {
                t.kind = sup.equals("BaseMapper") ? "mapper" : "service";
                t.stereotyped = true; return;
            }
        }
        // listener / scheduled-only classes still matter
        for (Method m : t.methods) for (Ann a : m.anns())
            if (Set.of("KafkaListener", "RabbitListener", "Scheduled", "StreamListener",
                    "EventListener", "TransactionalEventListener").contains(a.name())) {
                t.kind = "component"; t.stereotyped = true; return;
            }
        // functional WebFlux routes / Spring Cloud Stream functional bindings
        for (Method m : t.methods) {
            String ret = m.returnType();
            if (ret.startsWith("RouterFunction")
                || (m.anns().stream().anyMatch(a -> a.name().equals("Bean"))
                    && (ret.startsWith("Consumer") || ret.startsWith("Function") || ret.startsWith("Supplier")))) {
                t.kind = "component"; t.stereotyped = true; return;
            }
        }
    }

    void parseMembers(TypeInfo t, String body) {
        int i = 0, n = body.length();
        while (i < n) {
            int depth = 0, j = i;
            boolean inStr = false;
            while (j < n) {
                char c = body.charAt(j);
                if (inStr) { if (c == '"' && body.charAt(j - 1) != '\\') inStr = false; }
                else if (c == '"') inStr = true;
                else if (c == '(' || c == '[') depth++;
                else if (c == ')' || c == ']') depth--;
                else if (depth == 0 && (c == ';' || c == '{')) break;
                j++;
            }
            if (j >= n) break;
            String seg = body.substring(i, j).trim();
            if (body.charAt(j) == '{') {
                int end = matchBrace(body, j);
                String inner = body.substring(j + 1, Math.max(j + 1, end));
                handleBlock(t, seg, inner);
                i = end + 1;
            } else {
                handleStatement(t, seg);
                i = j + 1;
            }
        }
    }

    void handleBlock(TypeInfo t, String header, String inner) {
        if (header.isBlank()) return;
        // nested type, skipped — but Exception.class in an annotation
        // (@Transactional(rollbackFor = Exception.class)) is not one
        if (Pattern.compile("(?<![\\w.])(class|interface|enum|record)\\s+\\w+")
                .matcher(stripAnns(header)).find()) return;
        Matcher m = Pattern.compile("(\\w+)\\s*\\(([^)]*)\\)\\s*(?:throws[^{]*)?$").matcher(stripAnns(header).trim());
        if (!m.find()) return; // initializer block etc.
        String name = m.group(1);
        if (Set.of("if", "for", "while", "switch", "catch", "synchronized").contains(name)) return;
        String before = stripAnns(header).substring(0, m.start()).trim();
        String[] toks = before.split("\\s+");
        String ret = toks.length == 0 ? "" : toks[toks.length - 1];
        t.methods.add(new Method(name, annotations(header), rawParams(header, name, m.group(2)), inner, ret));
    }


    /** Parameter list from the original header (annotations intact, for
     *  OpenAPI param capture); the stripped copy loses @PathVariable etc. */
    static String rawParams(String header, String name, String fallback) {
        Matcher m = Pattern.compile("\\b" + Pattern.quote(name) + "\\s*\\(").matcher(header);
        int open = -1;
        while (m.find()) open = m.end() - 1;
        if (open < 0) return fallback;
        int close = matchParen(header, open);
        return header.substring(open + 1, Math.max(open + 1, close));
    }
    void handleStatement(TypeInfo t, String seg) {
        if (seg.isBlank()) return;
        Matcher c = Pattern.compile("static\\s+final\\s+String\\s+(\\w+)\\s*=\\s*(.+)$", Pattern.DOTALL).matcher(seg);
        if (c.find()) {
            String v = evalString(c.group(2).trim(), t);
            if (v != null) t.constants.put(c.group(1), v);
            return;
        }
        String clean = stripAnns(seg).trim();
        Matcher m = Pattern.compile("(\\w+)\\s*\\(([^)]*)\\)\\s*(?:throws.*)?$", Pattern.DOTALL).matcher(clean);
        if (m.find() && !clean.contains("=")) { // abstract/interface method
            String before = clean.substring(0, m.start()).trim();
            String[] toks = before.split("\\s+");
            t.methods.add(new Method(m.group(1), annotations(seg), rawParams(seg, m.group(1), m.group(2)), "",
                toks.length == 0 ? "" : toks[toks.length - 1]));
            return;
        }
        Matcher f = Pattern.compile("(?:private|protected|public)?\\s*(?:static\\s+)?(?:final\\s+)?([\\w.<>, ?\\[\\]]+?)\\s+(\\w+)\\s*(?:=.*)?$", Pattern.DOTALL).matcher(clean);
        if (f.find()) {
            String type = f.group(1).trim();
            if (!Set.of("return", "import", "package").contains(type))
                t.fields.add(new Field(f.group(2), simpleType(type), annotations(seg)));
        }
    }

    static String simpleType(String type) {
        type = type.replaceAll("<.*>", "").replace("[]", "").trim();
        int dot = type.lastIndexOf('.');
        return dot >= 0 ? type.substring(dot + 1) : type;
    }

    // ---------- graph emission ----------

    /** Endpoint parameters as "name:in:type:required;..." for OpenAPI export.
     *  in = path|query|header|body. Unannotated params matching a path
     *  variable are left to the exporter; other unannotated params are
     *  treated as query (Spring's default for simple types). */
    static String endpointParams(Method m) {
        List<String> out = new ArrayList<>();
        for (String raw : splitParams(m.params())) {
            String seg = raw.trim();
            if (seg.isBlank()) continue;
            String in = null, explicit = null;
            boolean required = true;
            Matcher am = Pattern.compile(
                "@(PathVariable|RequestParam|RequestHeader|RequestBody|ModelAttribute|CookieValue)\\b(\\((?:[^()\"]|\"[^\"]*\")*\\))?")
                .matcher(seg);
            if (am.find()) {
                in = switch (am.group(1)) {
                    case "PathVariable" -> "path";
                    case "RequestHeader" -> "header";
                    case "RequestBody" -> "body";
                    case "CookieValue" -> "cookie";
                    default -> "query";
                };
                String args = am.group(2) == null ? "" : am.group(2);
                explicit = firstGroup(args, Pattern.compile("(?:value|name)\\s*=\\s*\"([^\"]+)\""), null);
                if (explicit == null)
                    explicit = firstGroup(args, Pattern.compile("^\\(\\s*\"([^\"]+)\""), null);
                if (args.replaceAll("\\s+", "").contains("required=false")) required = false;
            }
            String clean = seg.replaceAll("@\\w+(\\([^)]*\\))?", " ").replace("final", " ").trim()
                .replaceAll("\\s+", " ");
            String[] toks = clean.split(" ");
            if (toks.length < 2) continue;
            String type = String.join(" ", Arrays.copyOf(toks, toks.length - 1));
            String name = explicit != null ? explicit : toks[toks.length - 1].replace("[]", "");
            if (Set.of("HttpServletRequest", "HttpServletResponse", "Model", "ModelMap",
                    "Principal", "Authentication", "BindingResult", "RedirectAttributes")
                    .contains(simpleType(type))) continue;
            out.add(name + ":" + (in == null ? "query" : in) + ":" + type + ":" + required);
        }
        return String.join(";", out);
    }

    /** Auth annotations recognised on controllers/handlers (Spring
     *  Security, JSR-250, Shiro, Sa-Token). */
    static final Set<String> AUTH_ANNS = Set.of(
        "PreAuthorize", "PostAuthorize", "Secured", "RolesAllowed", "PermitAll",
        "DenyAll", "RequiresPermissions", "RequiresRoles", "RequiresAuthentication",
        "RequiresUser", "SaCheckLogin", "SaCheckPermission", "SaCheckRole",
        "SaIgnore");
    static List<String> authAnns(List<Ann> anns) {
        return anns.stream().map(Ann::name).filter(AUTH_ANNS::contains).distinct().toList();
    }

    void emitType(TypeInfo t) {
        Node node = g.node(t.fqn, t.kind, t.simple);
        // security config anywhere: URL rules may cover bare endpoints
        if (t.anns.stream().anyMatch(a -> Set.of("EnableWebSecurity",
                "EnableGlobalMethodSecurity", "EnableMethodSecurity",
                "EnableWebFluxSecurity").contains(a.name()))
                || t.superTypes.contains("WebSecurityConfigurerAdapter")
                || t.methods.stream().anyMatch(m ->
                    simpleType(m.returnType()).equals("SecurityFilterChain")
                    || simpleType(m.returnType()).equals("SecurityWebFilterChain"))
                || t.imports.values().stream().anyMatch(v ->
                    v.contains("sa-token") || v.contains("cn.dev33.satoken")))
            g.securityConfigPresent = true;
        List<String> classAuth = authAnns(t.anns);
        if (!classAuth.isEmpty()) node.attrs.put("auth", String.join(",", classAuth));
        node.attrs.put("file", t.file);
        if (t.kotlin) { node.attrs.put("language", "kotlin"); node.confidence = "medium"; }
        Set<String> declared = g.declaredMethods.computeIfAbsent(t.fqn, k -> new TreeSet<>());
        t.methods.forEach(m -> { if (!m.name().equals(t.simple)) declared.add(m.key()); });
        boolean dubbo = t.anns.stream().anyMatch(a -> a.name().equals("DubboService"))
            || (t.imports.values().stream().anyMatch(v -> v.contains("dubbo"))
                && t.anns.stream().anyMatch(a -> a.name().equals("Service")));
        if (dubbo) {
            node.attrs.put("protocol", "dubbo");
            for (Ann a : t.anns) {
                String iface = annValue(a, t, "interfaceName", "interfaceClass", "value");
                if (iface != null && !iface.isBlank()) node.attrs.put("dubboInterface", iface);
            }
        }
        List<String> cached = new ArrayList<>(), async = new ArrayList<>();
        for (Method m : t.methods) for (Ann a : m.anns()) {
            if (Set.of("Cacheable", "CachePut", "CacheEvict").contains(a.name()))
                cached.add(m.name() + "(" + cacheNames(a, t) + ")");
            if (a.name().equals("Async")) async.add(m.name());
        }
        if (!cached.isEmpty()) node.attrs.put("cachedMethods", String.join(",", cached));
        if (!async.isEmpty()) node.attrs.put("asyncMethods", String.join(",", async));
        for (Ann a : t.anns) {
            if (a.name().equals("Transactional")) node.attrs.put("transactional", "class-level");
            if (a.name().equals("ConditionalOnProperty")) node.attrs.put("conditionalOnProperty", a.args().trim());
            if (a.name().equals("FeignClient")) {
                String svc = annValue(a, t, "name", "value");
                if (svc != null) node.attrs.put("service", svc);
                String url = annValue(a, t, "url");
                if (url != null) node.attrs.put("url", url);
            }
        }
        for (Ann a : t.anns) {
            if (a.name().equals("Table") || a.name().equals("TableName")) {
                String tbl = annValue(a, t, "name", "value");
                if (tbl != null) node.attrs.put("table", tbl);
            }
            if (a.name().equals("Profile")) node.attrs.put("profile", a.args().trim());
        }
        // methods the container/framework invokes directly: @Bean
        // definitions, exception handlers, AOP advice, lifecycle hooks.
        // Recorded so dead-code does not report them as unused.
        List<String> framework = new ArrayList<>();
        for (Method m : t.methods)
            if (m.anns().stream().anyMatch(a -> Set.of("Bean", "ExceptionHandler",
                    "InitBinder", "ModelAttribute", "Before", "After", "Around",
                    "AfterReturning", "AfterThrowing", "Pointcut",
                    "PostConstruct", "PreDestroy").contains(a.name())))
                framework.add(m.name());
        if (!framework.isEmpty()) node.attrs.put("frameworkMethods", String.join(",", framework));
        if (t.anns.stream().anyMatch(a -> a.name().equals("Aspect")))
            node.attrs.put("aspect", "true");
        if (t.anns.stream().anyMatch(a -> Set.of("ControllerAdvice", "RestControllerAdvice")
                .contains(a.name())))
            node.attrs.put("advice", "true");
        List<String> tx = new ArrayList<>();
        for (Method m : t.methods)
            if (m.anns().stream().anyMatch(a -> a.name().equals("Transactional"))) tx.add(m.name());
        if (!tx.isEmpty()) node.attrs.put("transactionalMethods", String.join(",", tx));
    }

    void emitRelations(TypeInfo t) {
        if (t.kind.equals("entity")) {
            Node self = g.nodes.get(t.fqn);
            String tbl = self == null ? null : self.attrs.get("table");
            if (tbl == null) tbl = snake(t.simple);
            String id = "table:" + tbl;
            g.node(id, "table", tbl);
            g.edge(t.fqn, id, "maps-to", t.simple, self != null && self.attrs.containsKey("table") ? "high" : "medium");
        }
        String entityArg = t.superGenerics.get("BaseMapper");
        if (entityArg != null) {
            TypeInfo ent = resolve(t, entityArg);
            if (ent != null && ent.kind.equals("entity")) {
                g.edge(t.fqn, ent.fqn, "maps-to", "BaseMapper<" + entityArg + ">");
            }
        }
        for (Method m : t.methods) {
            if (m.anns().stream().anyMatch(a -> a.name().equals("Bean"))) {
                String ret = simpleType(m.returnType());
                TypeInfo target = resolve(t, ret);
                if (target != null) {
                    if (!target.stereotyped) { target.kind = "bean"; target.stereotyped = true; emitType(target); }
                    g.edgeM(t.fqn, target.fqn, "defines", m.name() + "()", m.key(), null);
                } else if (!ret.isBlank() && Character.isUpperCase(ret.charAt(0))) {
                    String id = "bean:" + ret;
                    g.node(id, "bean", ret);
                    g.edgeM(t.fqn, id, "defines", m.name() + "()", m.key(), null);
                }
                for (String[] param : params(m.params())) {
                    TypeInfo dep = resolve(t, simpleType(param[0]));
                    if (dep != null && dep.stereotyped) g.edge(t.fqn, dep.fqn, "injects", param[1]);
                }
            }
        }
        // injection: fields + constructor params
        for (Field f : t.fields) {
            if (f.anns().stream().anyMatch(a -> a.name().equals("DubboReference"))) {
                TypeInfo target = resolve(t, f.type());
                if (target == null) {
                    String id = "dubbo:" + f.type();
                    Node dn = g.node(id, "dubbo", f.type());
                    dn.attrs.put("protocol", "dubbo");
                    g.edge(t.fqn, id, "dubbo-ref", f.name());
                } else {
                    if (!target.stereotyped) { target.kind = "service"; target.stereotyped = true; emitType(target); }
                    g.nodes.get(target.fqn).attrs.putIfAbsent("protocol", "dubbo");
                    g.edge(t.fqn, target.fqn, "dubbo-ref", f.name());
                }
                continue;
            }
            boolean injected = f.anns().stream().anyMatch(a ->
                Set.of("Autowired", "Resource", "Inject").contains(a.name()));
            TypeInfo target = resolve(t, f.type());
            if (target != null && target.stereotyped)
                g.edge(t.fqn, target.fqn, "injects", f.name(), injected ? "high" : "medium");
        }
        for (Method m : t.methods) {
            if (m.name().equals(t.simple)) { // constructor
                for (String[] param : params(m.params())) {
                    TypeInfo target = resolve(t, simpleType(param[0]));
                    if (target != null && target.stereotyped)
                        g.edge(t.fqn, target.fqn, "injects", param[1]);
                }
            }
        }
        // endpoints / listeners / scheduled / mapper SQL annotations
        String base = "";
        for (Ann a : t.anns)
            if (a.name().equals("RequestMapping")) {
                String v = annValue(a, t, "value", "path");
                if (v != null) base = v;
            }
        for (Method m : t.methods) {
            for (Ann a : m.anns()) {
                switch (a.name()) {
                    case "GetMapping", "PostMapping", "PutMapping", "DeleteMapping", "PatchMapping", "RequestMapping" -> {
                        if (!t.kind.equals("controller")) break;
                        String verb = switch (a.name()) {
                            case "GetMapping" -> "GET"; case "PostMapping" -> "POST";
                            case "PutMapping" -> "PUT"; case "DeleteMapping" -> "DELETE";
                            case "PatchMapping" -> "PATCH";
                            default -> {
                                String meth = firstGroup(a.args(), Pattern.compile("RequestMethod\\.(\\w+)"), "ANY");
                                yield meth;
                            }
                        };
                        String path = annValue(a, t, "value", "path");
                        String full = joinPath(base, path == null ? "" : path);
                        String id = verb + " " + full;
                        Node ep = g.node(id, "endpoint", id);
                        ep.attrs.put("handler", t.simple + "#" + m.name());
                        List<String> auth = new ArrayList<>(authAnns(t.anns));
                        authAnns(m.anns()).forEach(x -> { if (!auth.contains(x)) auth.add(x); });
                        if (!auth.isEmpty()) ep.attrs.put("auth", String.join(",", auth));
                        String epParams = endpointParams(m);
                        if (!epParams.isEmpty()) ep.attrs.put("params", epParams);
                        if (t.kotlin) { ep.attrs.put("language", "kotlin"); ep.confidence = "medium"; }
                        if (full.matches(".*\\{[\\w]+\\.[\\w.]+}.*")) ep.confidence = "medium";
                        g.edgeM(id, t.fqn, "handled-by", m.name(), null, m.key());
                    }
                    case "KafkaListener" -> {
                        for (String topic : annList(a, t, "topics", "value"))
                            g.edgeM(topicNode(topic), t.fqn, "consumed-by", m.name(), null, m.key());
                    }
                    case "RabbitListener" -> {
                        for (String q : annList(a, t, "queues", "value"))
                            g.edgeM(topicNode(q), t.fqn, "consumed-by", m.name(), null, m.key());
                    }
                    case "Scheduled" -> {
                        String id = "scheduled:" + t.simple + "#" + m.name();
                        Node sn = g.node(id, "scheduled", t.simple + "#" + m.name());
                        sn.attrs.put("schedule", a.args().trim());
                        g.edgeM(id, t.fqn, "triggers", m.name(), null, m.key());
                    }
                    case "Select", "Insert", "Update", "Delete" -> {
                        String sql = annValue(a, t, "value");
                        if (sql != null) emitSqlTables(t, m.name(), sql, null, m.key());
                    }
                    case "StreamListener" -> {
                        String target = annValue(a, t, "value", "target");
                        if (target == null || target.isBlank())
                            g.warnings.add("@StreamListener without target in " + t.simple + "#" + m.name());
                        else g.edgeM(topicNode(target), t.fqn, "consumed-by", m.name(), null, m.key());
                    }
                    case "EventListener", "TransactionalEventListener" -> {
                        String ev = annValue(a, t, "classes", "value");
                        if (ev == null) {
                            List<String[]> ps = params(m.params());
                            ev = ps.isEmpty() ? null : simpleType(ps.get(0)[0]);
                        }
                        if (ev == null || ev.isBlank())
                            g.warnings.add("@" + a.name() + " without event type in " + t.simple + "#" + m.name());
                        else {
                            String id = "event:" + simpleType(ev.replace(".class", ""));
                            g.node(id, "event", simpleType(ev.replace(".class", "")));
                            g.edgeM(id, t.fqn, "consumed-by", m.name(), null, m.key());
                        }
                    }
                    case "Cacheable", "CachePut", "CacheEvict" -> {
                        for (String name : cacheNames(a, t).split(",")) {
                            String id = "cache:" + name;
                            g.node(id, "cache", name);
                            g.edgeM(t.fqn, id, a.name().equals("CacheEvict") ? "evicts" : "caches",
                                m.name(), m.key(), null);
                        }
                    }
                    case "Async" -> g.edgeM(t.fqn, t.fqn, "async", m.name(), m.key(), m.key());
                    default -> {}
                }
            }
            emitCalls(t, m);
            emitPublishes(t, m);
            emitFunctional(t, m);
            emitRouterFunction(t, m);
        }
    }

    String cacheNames(Ann a, TypeInfo t) {
        List<String> names = annList(a, t, "cacheNames", "value", "cacheName");
        names.removeIf(String::isBlank);
        return names.isEmpty() ? "(unnamed)" : String.join(",", names);
    }

    /** Spring Cloud Stream functional binding: @Bean Consumer/Function/Supplier named by method. */
    void emitFunctional(TypeInfo t, Method m) {
        if (m.anns().stream().noneMatch(a -> a.name().equals("Bean"))) return;
        String ret = m.returnType();
        if (ret.startsWith("Consumer") || ret.startsWith("Function"))
            g.edgeM(topicNode(m.name()), t.fqn, "consumed-by", m.name(), null, m.key());
        else if (ret.startsWith("Supplier"))
            g.edgeM(t.fqn, topicNode(m.name()), "publishes", m.name(), m.key(), null);
    }

    /** WebFlux functional routes: builder .GET("path", this::handler) and predicate GET("path").
     *  Paths may be relative to a group prefix we cannot see; endpoints are medium confidence. */
    void emitRouterFunction(TypeInfo t, Method m) {
        boolean router = m.returnType().startsWith("RouterFunction")
            || m.body().contains("RouterFunctions.route") || m.body().contains("SpringdocRouteBuilder.route")
            || m.body().contains("RouterFunction<");
        if (!router) return;
        Set<String> seen = new HashSet<>();
        // single nest path("/prefix") in the method applies to all its routes
        Set<String> prefixes = new TreeSet<>();
        Matcher nest = Pattern.compile("\\bpath\\s*\\(\\s*\"([^\"]+)\"").matcher(m.body());
        while (nest.find()) prefixes.add(nest.group(1));
        String prefix = prefixes.size() == 1 ? prefixes.iterator().next() : "";
        Matcher builder = Pattern.compile("\\.(GET|POST|PUT|DELETE|PATCH|HEAD|OPTIONS)\\s*\\(\\s*\"([^\"]*)\"(?:\\s*,\\s*((?:this|\\w+)::\\w+))?")
            .matcher(m.body());
        while (builder.find()) emitRoute(t, m, builder.group(1), joinPath(prefix, builder.group(2)), builder.group(3), seen);
        Matcher pred = Pattern.compile("(?<![\\w.])(GET|POST|PUT|DELETE|PATCH|HEAD|OPTIONS)\\s*\\(\\s*\"([^\"]*)\"\\s*\\)")
            .matcher(m.body());
        while (pred.find()) emitRoute(t, m, pred.group(1), joinPath(prefix, pred.group(2)), null, seen);
        if (seen.isEmpty())
            g.warnings.add("functional WebFlux routes in " + t.simple + "#" + m.name()
                + " not extracted (no literal verb+path found)");
        else routerClasses.add(t.fqn);
    }

    void emitRoute(TypeInfo t, Method m, String verb, String path, String handler, Set<String> seen) {
        String full = joinPath("", path == null ? "" : path);
        String id = verb + " " + full;
        if (!seen.add(id + "|" + handler)) return;
        Node ep = g.node(id, "endpoint", id);
        ep.confidence = "medium";
        boolean selfHandler = handler != null && handler.startsWith("this::");
        String handlerMethod = selfHandler ? handler.substring(6) : m.name();
        String handlerKey = t.methods.stream().filter(x -> x.name().equals(handlerMethod))
            .map(Method::key).distinct().count() == 1
            ? t.methods.stream().filter(x -> x.name().equals(handlerMethod)).findFirst().get().key()
            : handlerMethod;
        ep.attrs.put("handler", handler == null || selfHandler
            ? t.simple + "#" + handlerMethod : handler);
        ep.attrs.put("functional", "true");
        List<String> auth = new ArrayList<>(authAnns(t.anns));
        authAnns(m.anns()).forEach(x -> { if (!auth.contains(x)) auth.add(x); });
        if (!auth.isEmpty()) ep.attrs.put("auth", String.join(",", auth));
        g.edgeM(id, t.fqn, "handled-by", handler == null ? m.name() : handler,
            null, handler == null || selfHandler ? handlerKey : null);
    }

    void emitCalls(TypeInfo t, Method m) {
        if (m.body().isBlank()) return;
        Map<String, String> varTypes = new HashMap<>();
        for (Field f : t.fields) varTypes.put(f.name(), f.type());
        for (String[] p : params(m.params())) varTypes.put(p[1], simpleType(p[0]));
        Matcher local = Pattern.compile("\\b([A-Z]\\w*)\\s+(\\w+)\\s*(?:=|;)").matcher(m.body());
        while (local.find()) varTypes.put(local.group(2), local.group(1));
        Matcher call = Pattern.compile("\\b(\\w+)\\.(\\w+)\\s*\\(").matcher(m.body());
        while (call.find()) {
            String recv = call.group(1), callee = call.group(2);
            String typeName = varTypes.get(recv);
            if (typeName == null && Character.isUpperCase(recv.charAt(0))) typeName = recv; // static call
            if (typeName == null) continue;
            TypeInfo target = resolve(t, typeName);
            if (target == null || target.fqn.equals(t.fqn)) continue;
            if (!target.stereotyped) {
                boolean dubboRef = t.fields.stream().anyMatch(f -> f.name().equals(recv)
                    && f.anns().stream().anyMatch(a -> a.name().equals("DubboReference")));
                if (!dubboRef) continue;
                target.kind = "service"; target.stereotyped = true; emitType(target);
                g.nodes.get(target.fqn).attrs.putIfAbsent("protocol", "dubbo");
            }
            int argc = countArgs(m.body(), call.end() - 1);
            g.edgeM(t.fqn, target.fqn, "calls", m.name() + " -> " + callee + "/" + argc,
                m.key(), callee + "/" + argc);
        }
        // intra-class calls: recorded for method-level trace/impact, not graph edges.
        // Callee resolved to name/arity when the call-site argument count picks one overload.
        Map<String, Set<String>> declared = new HashMap<>();
        t.methods.forEach(x -> declared.computeIfAbsent(x.name(), k -> new TreeSet<>()).add(x.key()));
        Set<String> callees = g.selfCalls.computeIfAbsent(t.fqn, k -> new HashMap<>())
            .computeIfAbsent(m.key(), k -> new TreeSet<>());
        Matcher self = Pattern.compile("(?<![\\w.])this\\.(\\w+)\\s*\\(").matcher(m.body());
        while (self.find()) {
            String c = self.group(1);
            if (declared.containsKey(c) && !c.equals(m.name()))
                callees.add(resolveCallee(declared.get(c), c, countArgs(m.body(), self.end() - 1)));
        }
        Matcher bare = Pattern.compile("(?<![\\w.])(\\w+)\\s*\\(").matcher(m.body());
        while (bare.find()) {
            String c = bare.group(1);
            if (declared.containsKey(c) && !c.equals(m.name())
                && !Set.of("if", "for", "while", "switch", "catch", "return", "new").contains(c))
                callees.add(resolveCallee(declared.get(c), c, countArgs(m.body(), bare.end() - 1)));
        }
        if (callees.isEmpty()) g.selfCalls.get(t.fqn).remove(m.key());
    }

    void emitPublishes(TypeInfo t, Method m) {
        Matcher send = Pattern.compile("(?:kafkaTemplate|rabbitTemplate|streamBridge|publisher|producer)\\w*\\.(?:send|convertAndSend|publish)\\s*\\(\\s*(\"[^\"]*\"|[\\w.]+)").matcher(m.body());
        while (send.find()) {
            String v = evalString(send.group(1), t);
            if (v != null && !v.contains("{"))
                g.edgeM(t.fqn, topicNode(v), "publishes", m.name(), m.key(), null);
            else
                g.warnings.add("unresolved publish topic in " + t.simple + "#" + m.name());
        }
        Matcher ev = Pattern.compile("publishEvent\\s*\\(\\s*new\\s+(\\w+)").matcher(m.body());
        while (ev.find()) {
            String id = "event:" + ev.group(1);
            g.node(id, "event", ev.group(1));
            g.edgeM(t.fqn, id, "publishes", m.name(), m.key(), null);
        }
    }

    String topicNode(String topic) {
        String id = "topic:" + topic;
        g.node(id, "topic", topic);
        return id;
    }

    void emitSqlTables(TypeInfo t, String stmt, String sql, Boolean writeOverride, String methodKey) {
        String up = sql.toUpperCase(Locale.ROOT).trim();
        boolean write = writeOverride != null ? writeOverride
            : up.startsWith("INSERT") || up.startsWith("UPDATE") || up.startsWith("DELETE")
              || up.contains(" INSERT INTO ") || up.contains(" UPDATE ") && up.contains(" SET ");
        Set<String> tables = new TreeSet<>();
        Matcher tm = Pattern.compile("(?i)\\b(?:FROM|JOIN|INTO|UPDATE|TRUNCATE(?:\\s+TABLE)?)\\s+[`\"']?([\\w.]+)").matcher(sql);
        while (tm.find()) {
            String name = tm.group(1);
            if (name.contains(".") && !name.toLowerCase(Locale.ROOT).startsWith("information_schema."))
                name = name.substring(name.lastIndexOf('.') + 1);
            if (!Set.of("select", "where", "dual").contains(name.toLowerCase(Locale.ROOT))) tables.add(name);
        }
        for (String table : tables) {
            String id = "table:" + table;
            g.node(id, "table", table);
            g.edgeM(t.fqn, id, write ? "writes" : "reads", stmt, methodKey, null);
        }
        if (tables.isEmpty()) g.warnings.add("no table extracted from SQL in " + t.simple + "#" + stmt);
    }

    // ---------- MyBatis XML ----------

    void parseMapperXml(Path root, Path p) {
        String xml;
        try { xml = Files.readString(p); }
        catch (IOException e) {
            g.warnings.add("unreadable XML (binary or invalid UTF-8?): " + root.relativize(p));
            return;
        }
        if (!xml.contains("<mapper")) return;
        String ns = firstGroup(xml, Pattern.compile("<mapper[^>]*namespace\s*=\s*\"([^\"]+)\""), null);
        if (ns == null) {
            g.warnings.add("mapper XML without namespace: " + root.relativize(p));
            return;
        }
        TypeInfo t = byFqn.get(ns);
        if (t == null) {
            t = new TypeInfo(); t.fqn = ns; t.simple = ns.substring(ns.lastIndexOf('.') + 1);
            t.kind = "mapper"; t.stereotyped = true; t.file = root.relativize(p).toString();
            byFqn.put(ns, t);
            emitType(t);
            g.warnings.add("mapper XML namespace has no matching Java type: " + ns);
        }
        // Manual tag scan instead of DOTALL regexes: thousands of unclosed
        // statements must stay linear, not quadratic backtracking.
        Map<String, String> fragments = new HashMap<>();
        for (String[] frag : xmlBlocks(xml, "sql")) fragments.put(frag[0], frag[1]);
        boolean any = false;
        for (String verb : List.of("select", "insert", "update", "delete")) {
            for (String[] stmt : xmlBlocks(xml, verb)) {
                any = true;
                String stmtName = stmt[0];
                String stmtKey = stmtName;
                List<String> overloads = t.methods.stream().filter(x -> x.name().equals(stmtName))
                    .map(Method::key).distinct().toList();
                if (overloads.size() == 1) stmtKey = overloads.get(0);
                g.declaredMethods.computeIfAbsent(ns, k -> new TreeSet<>()).add(stmtKey);
                String sql = expandIncludes(stmt[1], fragments, new HashSet<>(), 0)
                    .replaceAll("(?s)<!--.*?-->", " ")
                    .replaceAll("<[^>]+>", " ")
                    .replaceAll("#\\{[^}]+}", "?").replaceAll("\\$\\{[^}]+}", "?");
                emitSqlTables(t, stmtName, sql, !verb.equals("select"), stmtKey);
            }
        }
        if (!any) g.warnings.add("mapper XML with no statements (missing or malformed): " + root.relativize(p));
    }

    /** [id, body] pairs for <tag id="...">...</tag>; unclosed tags end the
     *  scan for that verb (malformed input degrades, never hangs). */
    List<String[]> xmlBlocks(String xml, String tag) {
        List<String[]> out = new ArrayList<>();
        String open = "<" + tag, close = "</" + tag + ">";
        int i = 0;
        while ((i = xml.indexOf(open, i)) >= 0) {
            int after = i + open.length();
            if (after < xml.length() && (Character.isLetterOrDigit(xml.charAt(after))
                    || xml.charAt(after) == '-' || xml.charAt(after) == '_')) { i = after; continue; }
            int gt = xml.indexOf('>', after);
            if (gt < 0) break;
            String attrs = xml.substring(after, gt);
            String id = firstGroup(attrs, Pattern.compile("\\bid\\s*=\\s*\"([^\"]+)\""), null);
            if (attrs.stripTrailing().endsWith("/")) { i = gt + 1; continue; } // self-closing
            int end = xml.indexOf(close, gt + 1);
            if (end < 0) break; // unclosed: rest is malformed
            if (id != null) out.add(new String[]{id, xml.substring(gt + 1, end)});
            i = end + close.length();
        }
        return out;
    }

    private static final Pattern INCLUDE =
        Pattern.compile("<include\\b[^>]*\\brefid\\s*=\\s*\"([^\"]+)\"[^>]*(?:/>|>.*?</include>)",
            Pattern.DOTALL);

    /** Expand <include refid="x"/> (same-file fragments; cross-file refids
     *  stay unexpanded). Depth-capped and cycle-safe; sibling includes of
     *  the same fragment each expand. */
    String expandIncludes(String sql, Map<String, String> fragments, Set<String> seen, int depth) {
        if (depth > 32) {
            g.warnings.add("mapper <include> nested too deep (>32), truncated");
            return " ";
        }
        Matcher im = INCLUDE.matcher(sql);
        StringBuilder out = new StringBuilder();
        while (im.find()) {
            String ref = im.group(1);
            String frag = fragments.get(ref);
            if (frag == null) frag = fragments.get(ref.substring(ref.lastIndexOf('.') + 1));
            String replacement = " ";
            if (frag != null && !seen.contains(ref)) {
                Set<String> next = new HashSet<>(seen);
                next.add(ref);
                replacement = expandIncludes(frag, fragments, next, depth + 1);
            }
            im.appendReplacement(out, Matcher.quoteReplacement(replacement));
        }
        im.appendTail(out);
        return out.toString();
    }

    // ---------- resolution & annotation helpers ----------

    final Map<String, TypeInfo> resolveCache = new HashMap<>();
    TypeInfo resolve(TypeInfo from, String simple) {
        if (simple == null || simple.isBlank()) return null;
        String cacheKey = from.fqn + "|" + simple;
        if (resolveCache.containsKey(cacheKey)) return resolveCache.get(cacheKey);
        TypeInfo resolved = resolveUncached(from, simple);
        resolveCache.put(cacheKey, resolved);
        return resolved;
    }
    TypeInfo resolveUncached(TypeInfo from, String simple) {
        String imported = from.imports.get(simple);
        if (imported != null && byFqn.containsKey(imported)) return byFqn.get(imported);
        String samePkg = from.pkg.isEmpty() ? simple : from.pkg + "." + simple;
        if (byFqn.containsKey(samePkg)) return byFqn.get(samePkg);
        List<TypeInfo> cands = bySimple.getOrDefault(simple, List.of());
        if (cands.size() == 1) return cands.get(0);
        if (cands.size() > 1)
            g.warnings.add("ambiguous type " + simple + " referenced from " + from.fqn
                + " (" + cands.size() + " candidates, no import to disambiguate)");
        return null;
    }

    List<Ann> annotations(String header) {
        List<Ann> out = new ArrayList<>();
        // @Select and @org.apache.ibatis.annotations.Select alike:
        // the annotation name is the last dotted segment
        Matcher m = Pattern.compile("@([\\w.]+)").matcher(header);
        while (m.find()) {
            int i = m.end();
            while (i < header.length() && Character.isWhitespace(header.charAt(i))) i++;
            String args = "";
            if (i < header.length() && header.charAt(i) == '(') {
                int end = matchParen(header, i);
                args = header.substring(i + 1, Math.max(i + 1, end));
            }
            String dotted = m.group(1);
            out.add(new Ann(dotted.substring(dotted.lastIndexOf('.') + 1), args));
        }
        return out;
    }

    String annValue(Ann a, TypeInfo t, String... keys) {
        for (String key : keys) {
            Matcher m = Pattern.compile("\\b" + key + "\\s*=\\s*(\"[^\"]*\"(?:\\s*\\+\\s*(?:\"[^\"]*\"|[\\w.]+))*|[\\w.]+(?:\\s*\\+\\s*(?:\"[^\"]*\"|[\\w.]+))*)").matcher(a.args());
            if (m.find()) return evalString(m.group(1), t);
        }
        // positional first string expression
        String args = a.args().trim();
        if (args.startsWith("\"") || args.matches("[\\w.]+(\\s*\\+.*)?")) {
            String first = splitTop(args).get(0).trim();
            boolean named = first.matches("^\\w+\\s*=.*") && !first.startsWith("\"");
            if (!named) return evalString(first, t);
        }
        return null;
    }

    List<String> annList(Ann a, TypeInfo t, String... keys) {
        List<String> out = new ArrayList<>();
        String args = a.args();
        for (String key : keys) {
            Matcher m = Pattern.compile("\\b" + key + "\\s*=\\s*(\\{[^}]*}|\"[^\"]*\"|[\\w.]+)").matcher(args);
            if (m.find()) {
                for (String part : splitTop(m.group(1).replaceAll("^\\{|}$", ""))) {
                    String v = evalString(part.trim(), t);
                    if (v != null) out.add(v);
                }
                return out;
            }
        }
        String v = annValue(a, t);
        if (v != null) out.add(v);
        return out;
    }

    /** Evaluate a string literal / constant / concatenation; null if unknown, {X} placeholder kept visible. */
    String evalString(String expr, TypeInfo t) {
        if (expr == null) return null;
        expr = expr.trim();
        StringBuilder b = new StringBuilder();
        boolean any = false;
        for (String part : splitPlus(expr)) {
            part = part.trim();
            if (part.startsWith("\"") && part.endsWith("\"") && part.length() >= 2) {
                b.append(part, 1, part.length() - 1); any = true;
            } else if (t != null && t.constants.containsKey(part)) {
                b.append(t.constants.get(part)); any = true;
            } else if (globalConstants.containsKey(part)) {
                b.append(globalConstants.get(part)); any = true;
            } else if (part.endsWith(".class")) {
                b.append(part, 0, part.length() - 6); any = true;
            } else if (part.matches("[\\w.]+")) {
                b.append('{').append(part).append('}'); any = true;
                g.warnings.add("unresolved constant " + part + (t == null ? "" : " in " + t.simple));
            } else return null;
        }
        if (!any) return null;
        return resolvePlaceholders(b.toString());
    }

    String resolvePlaceholders(String v) {
        Matcher m = Pattern.compile("\\$\\{([^}:]+)(?::([^}]*))?}").matcher(v);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String key = m.group(1).trim(), dflt = m.group(2);
            String val = properties.get(key);
            if (val == null) val = dflt;
            if (val == null) {
                g.warnings.add("unresolved placeholder ${" + key + "} (no application config value, no default)");
                val = m.group(0);
            }
            m.appendReplacement(out, Matcher.quoteReplacement(val));
        }
        m.appendTail(out);
        return out.toString();
    }

    static String snake(String camel) {
        return camel.replaceAll("([a-z0-9])([A-Z])", "$1_$2").toLowerCase(Locale.ROOT);
    }

    void parseSuperTypes(TypeInfo t, String header) {
        String clean = stripAnns(header);
        Matcher m = Pattern.compile("\\b(?:extends|implements)\\s+([^{]+)").matcher(clean);
        while (m.find()) {
            for (String part : splitTop(m.group(1))) {
                part = part.trim();
                Matcher gm = Pattern.compile("^([\\w.]+)\\s*(?:<\\s*([\\w.]+))?").matcher(part);
                if (gm.find()) {
                    String sup = simpleType(gm.group(1));
                    t.superTypes.add(sup);
                    if (gm.group(2) != null) t.superGenerics.put(sup, simpleType(gm.group(2)));
                }
            }
        }
    }

    /** Interfaces implemented by stereotyped classes become graph nodes too,
     *  so controller -> service interface -> impl -> mapper stays connected. */
    void propagateInterfaces() {
        Map<String, List<TypeInfo>> impls = new HashMap<>();
        for (TypeInfo t : byFqn.values()) {
            if (!t.stereotyped || t.declKind.equals("interface")) continue;
            for (String sup : t.superTypes) {
                TypeInfo iface = resolve(t, sup);
                if (iface != null && iface.declKind.equals("interface"))
                    impls.computeIfAbsent(iface.fqn, k -> new ArrayList<>()).add(t);
            }
        }
        for (var e : impls.entrySet()) {
            TypeInfo iface = byFqn.get(e.getKey());
            if (!iface.stereotyped) {
                iface.kind = e.getValue().get(0).kind;
                iface.stereotyped = true;
            }
            if (e.getValue().size() > 1)
                g.warnings.add("multiple implementations of " + iface.fqn + ": "
                    + e.getValue().stream().map(x -> x.simple).sorted().toList()
                    + " (injection point decides at runtime; graph shows all)");
        }
    }

    void emitInterfaceEdges() {
        for (TypeInfo t : byFqn.values()) {
            if (!t.stereotyped || t.declKind.equals("interface")) continue;
            for (String sup : t.superTypes) {
                TypeInfo iface = resolve(t, sup);
                if (iface != null && iface.declKind.equals("interface") && iface.stereotyped)
                    g.edge(iface.fqn, t.fqn, "implemented-by", t.simple);
            }
        }
    }

    void markMapperXmlTypes(List<Path> xmlFiles) {
        for (Path p : xmlFiles) {
            String xml;
            try { xml = Files.readString(p); } catch (IOException e) { continue; }
            if (!xml.contains("<mapper")) continue;
            String ns = firstGroup(xml, Pattern.compile("<mapper[^>]*namespace\\s*=\\s*\"([^\"]+)\""), null);
            if (ns == null) continue;
            TypeInfo t = byFqn.get(ns);
            if (t != null && !t.stereotyped) { t.kind = "mapper"; t.stereotyped = true; }
        }
    }

    void parseConfig(Path root, Path p) {
        String name = p.getFileName().toString();
        Matcher pm = Pattern.compile("application-([\\w]+)\\.").matcher(name);
        curProfile = pm.find() ? pm.group(1) : null;
        if (curProfile != null) profiles.add(curProfile);
        List<String> lines;
        try { lines = Files.readAllLines(p); }
        catch (IOException e) {
            g.warnings.add("unreadable config (binary or invalid UTF-8?): " + root.relativize(p));
            return;
        }
        if (name.endsWith(".properties")) {
            for (String line : lines) {
                line = line.trim();
                if (line.isEmpty() || line.startsWith("#") || line.startsWith("!")) continue;
                int eq = line.indexOf('=');
                if (eq > 0) putProp(line.substring(0, eq).trim(), line.substring(eq + 1).trim());
            }
        } else {
            Deque<String[]> stack = new ArrayDeque<>(); // [indent, key]
            for (String raw : lines) {
                if (raw.isBlank() || raw.trim().startsWith("#") || raw.trim().equals("---")) continue;
                int indent = raw.length() - raw.stripLeading().length();
                String line = raw.trim();
                int colon = line.indexOf(':');
                if (colon <= 0) continue;
                String key = line.substring(0, colon).trim();
                String val = line.substring(colon + 1).trim().replaceAll("^['\"]|['\"]$", "");
                while (!stack.isEmpty() && Integer.parseInt(stack.peek()[0]) >= indent) stack.pop();
                if (stack.size() > 64) { // adversarial nesting: flatten, don't build O(n^2) keys
                    g.warnings.add("config nested too deep (>64), deeper keys ignored: " + root.relativize(p));
                    continue;
                }
                List<String> path = new ArrayList<>();
                stack.descendingIterator().forEachRemaining(a -> path.add(a[1]));
                String full = path.isEmpty() ? key : String.join(".", path) + "." + key;
                if (val.isEmpty()) stack.push(new String[]{String.valueOf(indent), key});
                else putProp(full, val);
            }
        }
    }

    void putProp(String key, String val) {
        properties.put(key, val);
        if (curProfile == null) g.baseProperties.put(key, val);
        else g.profileProperties.computeIfAbsent(curProfile, k -> new HashMap<>()).put(key, val);
        if (key.equals("spring.profiles.active") || key.equals("spring.config.activate.on-profile"))
            for (String prof : val.split(",")) profiles.add(prof.trim());
    }

    static List<String> splitPlus(String s) {
        List<String> out = new ArrayList<>();
        boolean inStr = false; int start = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"') inStr = !inStr;
            else if (c == '+' && !inStr) { out.add(s.substring(start, i)); start = i + 1; }
        }
        out.add(s.substring(start));
        return out;
    }
    static List<String> splitTop(String s) {
        List<String> out = new ArrayList<>();
        boolean inStr = false; int depth = 0, start = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"') inStr = !inStr;
            else if (!inStr && (c == '(' || c == '{' || c == '[')) depth++;
            else if (!inStr && (c == ')' || c == '}' || c == ']')) depth--;
            else if (c == ',' && !inStr && depth == 0) { out.add(s.substring(start, i)); start = i + 1; }
        }
        out.add(s.substring(start));
        return out;
    }
    static String resolveCallee(Set<String> keys, String name, int argc) {
        String exact = name + "/" + argc;
        if (keys.contains(exact)) return exact;
        return keys.size() == 1 ? keys.iterator().next() : name;
    }
    /** Split a parameter list on top-level commas, respecting generics <...>. */
    static List<String> splitParams(String s) {
        List<String> out = new ArrayList<>();
        boolean inStr = false; int depth = 0, start = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"') inStr = !inStr;
            else if (!inStr && (c == '(' || c == '{' || c == '[' || c == '<')) depth++;
            else if (!inStr && (c == ')' || c == '}' || c == ']' || c == '>')) depth--;
            else if (c == ',' && !inStr && depth == 0) { out.add(s.substring(start, i)); start = i + 1; }
        }
        out.add(s.substring(start));
        return out;
    }
    static List<String[]> params(String params) {
        List<String[]> out = new ArrayList<>();
        if (params.isBlank()) return out;
        for (String p : splitParams(params)) {
            String clean = p.replaceAll("@\\w+(\\([^)]*\\))?", "").replace("final", "").trim();
            String[] toks = clean.split("\\s+");
            if (toks.length >= 2)
                out.add(new String[]{String.join(" ", Arrays.copyOf(toks, toks.length - 1)),
                    toks[toks.length - 1].replace("[]", "")});
            else if (toks.length == 1 && !toks[0].isBlank())
                out.add(new String[]{toks[0], ""});
        }
        return out;
    }
    static String joinPath(String base, String path) {
        String joined = ("/" + base + "/" + path).replaceAll("/+", "/");
        if (joined.length() > 1 && joined.endsWith("/")) joined = joined.substring(0, joined.length() - 1);
        return joined;
    }
    static int countArgs(String s, int openParen) {
        int end = matchParen(s, openParen);
        String inside = s.substring(openParen + 1, Math.max(openParen + 1, end)).trim();
        return inside.isEmpty() ? 0 : splitParams(inside).size();
    }
    static int matchBrace(String s, int open) { return match(s, open, '{', '}'); }
    static int matchParen(String s, int open) { return match(s, open, '(', ')'); }
    static int match(String s, int open, char l, char r) {
        int depth = 0; boolean inStr = false;
        for (int i = open; i < s.length(); i++) {
            char c = s.charAt(i);
            if (inStr) { if (c == '"' && s.charAt(i - 1) != '\\') inStr = false; }
            else if (c == '"') inStr = true;
            else if (c == l) depth++;
            else if (c == r && --depth == 0) return i;
        }
        return s.length() - 1;
    }
    static String stripAnns(String s) {
        StringBuilder b = new StringBuilder();
        int i = 0;
        while (i < s.length()) {
            if (s.charAt(i) == '@' && i + 1 < s.length() && Character.isJavaIdentifierStart(s.charAt(i + 1))) {
                int j = i + 1;
                while (j < s.length() && (Character.isJavaIdentifierPart(s.charAt(j))
                        || s.charAt(j) == '.')) j++;
                int k = j;
                while (k < s.length() && Character.isWhitespace(s.charAt(k))) k++;
                if (k < s.length() && s.charAt(k) == '(') j = matchParen(s, k) + 1;
                i = j;
            } else b.append(s.charAt(i++));
        }
        return b.toString();
    }
    /** Strip comments and blank out char/text-block contents so braces
     *  inside literals never confuse brace matching. String literals are
     *  kept (paths/SQL live there) but capped: a multi-MB literal makes
     *  downstream regexes quadratic, and no route/SQL needs >1KB. */
    static String stripComments(String s) {
        StringBuilder b = new StringBuilder(s.length());
        int i = 0, n = s.length();
        while (i < n) {
            char c = s.charAt(i);
            if (c == '/' && i + 1 < n && s.charAt(i + 1) == '/') {
                while (i < n && s.charAt(i) != '\n') i++;
                continue;
            }
            if (c == '/' && i + 1 < n && s.charAt(i + 1) == '*') {
                int end = s.indexOf("*/", i + 2);
                i = end < 0 ? n : end + 2;
                b.append(' ');
                continue;
            }
            if (c == '"' && s.startsWith("\"\"\"", i)) { // text block
                int end = s.indexOf("\"\"\"", i + 3);
                int stop = end < 0 ? n : end;
                b.append("\"\"\"");
                for (int k = i + 3; k < stop; k++) b.append(s.charAt(k) == '\n' ? '\n' : ' ');
                if (end >= 0) b.append("\"\"\"");
                i = end < 0 ? n : end + 3;
                continue;
            }
            if (c == '"') {
                int j = i + 1;
                while (j < n) {
                    char d = s.charAt(j);
                    if (d == '\\') { j += 2; continue; }
                    if (d == '"' || d == '\n') break;
                    j++;
                }
                int cap = Math.min(j, i + 1 + 1024);
                b.append(s, i, cap);
                if (j < n && s.charAt(j) == '"') b.append('"');
                i = j < n && s.charAt(j) == '"' ? j + 1 : j;
                continue;
            }
            if (c == '\'') {
                int j = i + 1;
                while (j < n && j - i <= 8) {
                    char d = s.charAt(j);
                    if (d == '\\') { j += 2; continue; }
                    if (d == '\'' || d == '\n') break;
                    j++;
                }
                if (j < n && s.charAt(j) == '\'' && j - i <= 8) { b.append("' '"); i = j + 1; }
                else { b.append(c); i++; }
                continue;
            }
            b.append(c);
            i++;
        }
        return b.toString();
    }
    static String firstGroup(String s, Pattern p, String dflt) {
        Matcher m = p.matcher(s);
        return m.find() ? m.group(1) : dflt;
    }
}

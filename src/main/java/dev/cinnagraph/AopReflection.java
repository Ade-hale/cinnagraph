package dev.cinnagraph;

import java.util.*;
import java.util.regex.*;

/**
 * Static layer for AOP and reflection — the two places a plain call graph
 * goes blind.
 *
 * AOP: @Aspect advice pointcuts are parsed into `intercepts` edges
 * (aspect -> target class/method, advice type in the label). Supported
 * pointcut designators: execution(...), @annotation(...), within(...),
 * bean(...), named @Pointcut references, and && / || / ! combinations of
 * those. Anything else (args, @within, call, get/set, ...) is not guessed:
 * it becomes a warning and the advice is marked medium confidence.
 *
 * Reflection: literal Class.forName("...") chains, getMethod/getField
 * with literal names, newInstance, and Method.invoke on a variable whose
 * origin was a literal getMethod all become `reflects` edges. Dynamically
 * built class/method names become warnings, not edges.
 */
final class AopReflection {
    private final Scanner sc;
    private final Graph g;
    AopReflection(Scanner sc) { this.sc = sc; this.g = sc.g; }

    static void emit(Scanner sc) {
        AopReflection ar = new AopReflection(sc);
        ar.emitAspects();
        ar.emitReflection();
    }

    // ---------- AOP ----------

    /** One pointcut candidate: a target type plus a method key (null = whole class). */
    record Cand(Scanner.TypeInfo type, String method) {}

    void emitAspects() {
        // named pointcuts: "AspectFqn#name" and bare "name" (same aspect) -> expression
        Map<String, String> named = new HashMap<>();
        for (Scanner.TypeInfo t : sc.byFqn.values()) {
            if (!isAspect(t)) continue;
            for (Scanner.Method m : t.methods)
                for (Scanner.Ann a : m.anns())
                    if (a.name().equals("Pointcut")) {
                        String expr = adviceExpr(a, t);
                        if (expr != null) named.put(t.fqn + "#" + m.name(), expr);
                    }
        }
        for (Scanner.TypeInfo t : sc.byFqn.values()) {
            if (!isAspect(t) || !t.stereotyped) continue;
            for (Scanner.Method m : t.methods) {
                for (Scanner.Ann a : m.anns()) {
                    if (!Set.of("Before", "After", "Around", "AfterReturning", "AfterThrowing")
                            .contains(a.name())) continue;
                    String expr = adviceExpr(a, t);
                    if (expr == null || expr.isBlank()) {
                        g.warnings.add("@" + a.name() + " without pointcut in "
                            + t.simple + "#" + m.name() + " (medium confidence, not followed)");
                        continue;
                    }
                    Set<Cand> cands = evalPointcut(expr, t, named, new HashSet<>());
                    if (cands == null) continue; // warning already recorded
                    for (Cand c : cands) {
                        if (c.type().fqn.equals(t.fqn)) continue; // aspects don't advise themselves
                        String conf = expr.contains("*") || expr.contains("bean(")
                            ? "medium" : "high";
                        g.edge(t.fqn, c.type().fqn, "intercepts",
                            "@" + a.name() + " " + m.name() + "()", conf, m.key(), c.method());
                    }
                    if (cands.isEmpty())
                        g.warnings.add("pointcut matched no scanned type in " + t.simple
                            + "#" + m.name() + ": " + expr + " (medium confidence)");
                }
            }
        }
    }

    /** Pointcut expression from an advice/@Pointcut annotation. Usually a
     *  string literal; @annotation(a.Log) style values are not strings and
     *  come through raw. */
    String adviceExpr(Scanner.Ann a, Scanner.TypeInfo t) {
        String v = sc.annValue(a, t, "pointcut", "value");
        if (v != null && !v.isBlank()) return v;
        String raw = a.args().trim()
            .replaceFirst("^(pointcut|value)\\s*=\\s*", "");
        return raw.isBlank() ? null : raw;
    }

    static boolean isAspect(Scanner.TypeInfo t) {
        return t.anns.stream().anyMatch(a -> a.name().equals("Aspect"));
    }

    /**
     * Evaluate a pointcut expression to candidates. Returns null when the
     * expression uses a designator we do not parse (warning recorded).
     * && intersects, || unions, ! subtracts (a lone negation is unsupported:
     * "everything except X" is not a set we will invent).
     */
    Set<Cand> evalPointcut(String expr, Scanner.TypeInfo aspect,
                           Map<String, String> named, Set<String> seenRefs) {
        expr = expr.trim();
        // strip one layer of wrapping parens that spans the whole expression
        while (expr.startsWith("(") && Scanner.matchParen(expr, 0) == expr.length() - 1)
            expr = expr.substring(1, expr.length() - 1).trim();
        List<String> orParts = splitTopOp(expr, "||");
        if (orParts.size() > 1) {
            Set<Cand> out = new LinkedHashSet<>();
            for (String part : orParts) {
                Set<Cand> sub = evalPointcut(part, aspect, named, seenRefs);
                if (sub == null) return null;
                out.addAll(sub);
            }
            return out;
        }
        List<String> andParts = splitTopOp(expr, "&&");
        if (andParts.size() > 1) {
            Set<Cand> acc = null;
            for (String part : andParts) {
                String p = part.trim();
                boolean neg = p.startsWith("!");
                Set<Cand> sub = evalPointcut(neg ? p.substring(1) : p, aspect, named, seenRefs);
                if (sub == null) return null;
                if (acc == null) {
                    if (neg) return unsupported(expr, aspect);
                    acc = sub;
                } else if (neg) acc = subtract(acc, sub);
                else acc = intersect(acc, sub);
            }
            return acc;
        }
        if (expr.startsWith("!")) return unsupported(expr, aspect);
        return evalTerm(expr, aspect, named, seenRefs);
    }

    Set<Cand> unsupported(String expr, Scanner.TypeInfo aspect) {
        g.warnings.add("unresolved pointcut in " + aspect.simple + ": " + expr
            + " (medium confidence, not followed)");
        return null;
    }

    Set<Cand> evalTerm(String expr, Scanner.TypeInfo aspect,
                       Map<String, String> named, Set<String> seenRefs) {
        Matcher namedRef = Pattern.compile("^(?:([\\w.]+)\\.)?(\\w+)\\s*\\(\\s*\\)$").matcher(expr);
        if (namedRef.matches() && !isDesignator(namedRef.group(2))) {
            String key = null;
            if (namedRef.group(1) != null) {
                Scanner.TypeInfo owner = sc.byFqn.get(namedRef.group(1));
                if (owner == null) owner = sc.resolve(aspect,
                    namedRef.group(1).substring(namedRef.group(1).lastIndexOf('.') + 1));
                if (owner != null) key = owner.fqn + "#" + namedRef.group(2);
            } else key = aspect.fqn + "#" + namedRef.group(2);
            String target = key == null ? null : named.get(key);
            if (target == null || !seenRefs.add(key)) return unsupported(expr, aspect);
            return evalPointcut(target, aspect, named, seenRefs);
        }
        Matcher des = Pattern.compile("^@?(\\w+)\\s*\\((.*)\\)$", Pattern.DOTALL).matcher(expr);
        if (!des.matches()) return unsupported(expr, aspect);
        String kind = des.group(1), inside = des.group(2).trim();
        return switch (kind) {
            case "execution" -> evalExecution(inside, aspect);
            case "within" -> evalWithin(inside, false);
            case "annotation" -> evalAnnotation(inside);
            case "bean" -> evalBean(inside);
            default -> unsupported(expr, aspect);
        };
    }

    static boolean isDesignator(String s) {
        return Set.of("execution", "within", "bean", "args", "target", "this",
            "call", "get", "set", "initialization", "preinitialization",
            "staticinitialization", "handler", "adviceexecution", "cflow",
            "cflowbelow", "if").contains(s);
    }

    /** execution([modifiers] returnType [pkg.Class.]method(params)) */
    Set<Cand> evalExecution(String inside, Scanner.TypeInfo aspect) {
        int open = inside.lastIndexOf('(');
        if (open < 0) return unsupported("execution(" + inside + ")", aspect);
        String head = inside.substring(0, open).trim();
        String[] toks = head.split("\\s+");
        String sig = toks[toks.length - 1]; // [pkg.Class.]method or method
        String classPat = null, methodPat = sig;
        int dot = sig.lastIndexOf('.');
        if (dot > 0) { classPat = sig.substring(0, dot); methodPat = sig.substring(dot + 1); }
        Set<Cand> out = new LinkedHashSet<>();
        for (Scanner.TypeInfo t : sc.byFqn.values()) {
            if (!t.stereotyped) continue;
            if (classPat != null && !classMatches(classPat, t)) continue;
            if (methodPat.equals("*")) { out.add(new Cand(t, null)); continue; }
            for (Scanner.Method m : t.methods)
                if (glob(methodPat, m.name()) && !m.name().equals(t.simple))
                    out.add(new Cand(t, m.key()));
        }
        return out;
    }

    Set<Cand> evalWithin(String inside, boolean unused) {
        String pat = inside.trim();
        boolean subtypes = pat.endsWith("+");
        if (subtypes) pat = pat.substring(0, pat.length() - 1);
        Set<Cand> out = new LinkedHashSet<>();
        for (Scanner.TypeInfo t : sc.byFqn.values()) {
            if (!t.stereotyped) continue;
            if (classMatches(pat, t) || (subtypes && isSubtype(t, pat)))
                out.add(new Cand(t, null));
        }
        return out;
    }

    boolean isSubtype(Scanner.TypeInfo t, String pat) {
        Deque<Scanner.TypeInfo> dq = new ArrayDeque<>(List.of(t));
        Set<String> seen = new HashSet<>();
        while (!dq.isEmpty()) {
            Scanner.TypeInfo cur = dq.poll();
            if (!seen.add(cur.fqn)) continue;
            for (String sup : cur.superTypes) {
                Scanner.TypeInfo s = sc.resolve(cur, sup);
                if (s == null) continue;
                if (classMatches(pat, s)) return true;
                dq.add(s);
            }
        }
        return false;
    }

    /** @annotation(com.acme.Log) / @annotation(Log): methods (or classes) carrying it. */
    Set<Cand> evalAnnotation(String inside) {
        String ann = inside.trim();
        String simple = ann.substring(ann.lastIndexOf('.') + 1);
        Set<Cand> out = new LinkedHashSet<>();
        for (Scanner.TypeInfo t : sc.byFqn.values()) {
            if (!t.stereotyped) continue;
            if (t.anns.stream().anyMatch(a -> a.name().equals(simple))) {
                out.add(new Cand(t, null));
                continue;
            }
            for (Scanner.Method m : t.methods)
                if (m.anns().stream().anyMatch(a -> a.name().equals(simple)))
                    out.add(new Cand(t, m.key()));
        }
        return out;
    }

    /** bean(orderService) / bean(*Service): match bean name (explicit or decapitalized). */
    Set<Cand> evalBean(String inside) {
        String pat = inside.trim();
        Set<Cand> out = new LinkedHashSet<>();
        for (Scanner.TypeInfo t : sc.byFqn.values()) {
            if (!t.stereotyped) continue;
            if (glob(pat, beanName(t))) out.add(new Cand(t, null));
        }
        return out;
    }

    String beanName(Scanner.TypeInfo t) {
        for (Scanner.Ann a : t.anns) {
            String v = sc.annValue(a, t, "value", "name");
            if (v != null && !v.isBlank() && !v.contains("{")
                    && Set.of("Service", "Component", "Repository", "Controller",
                        "RestController", "Configuration").contains(a.name()))
                return v;
        }
        String s = t.simple;
        return s.length() > 1 && Character.isUpperCase(s.charAt(0))
                && Character.isUpperCase(s.charAt(1))
            ? s : Character.toLowerCase(s.charAt(0)) + s.substring(1);
    }

    /** Class pattern: dotted, * = one segment (or part of one), .. = any depth. */
    static boolean classMatches(String pat, Scanner.TypeInfo t) {
        if (!pat.contains(".")) return glob(pat, t.simple);
        return dottedMatch(pat.split("\\.", -1), 0, t.fqn.split("\\."), 0);
    }
    static boolean dottedMatch(String[] pat, int pi, String[] name, int ni) {
        if (pi == pat.length) return ni == name.length;
        if (pat[pi].isEmpty()) { // ".." produces an empty segment: any depth
            for (int k = ni; k <= name.length; k++)
                if (dottedMatch(pat, pi + 1, name, k)) return true;
            return false;
        }
        if (ni >= name.length) return false;
        return glob(pat[pi], name[ni]) && dottedMatch(pat, pi + 1, name, ni + 1);
    }
    static boolean glob(String pat, String value) {
        if (!pat.contains("*")) return pat.equals(value);
        StringBuilder rx = new StringBuilder();
        for (String part : pat.split("\\*", -1)) {
            if (rx.length() > 0) rx.append(".*");
            rx.append(Pattern.quote(part));
        }
        return value.matches(rx.toString());
    }

    static Set<Cand> intersect(Set<Cand> a, Set<Cand> b) {
        Set<Cand> out = new LinkedHashSet<>();
        for (Cand x : a) for (Cand y : b) {
            if (!x.type().fqn.equals(y.type().fqn)) continue;
            if (x.method() == null) out.add(y);
            else if (y.method() == null || y.method().equals(x.method())) out.add(x);
        }
        return out;
    }
    static Set<Cand> subtract(Set<Cand> a, Set<Cand> b) {
        Set<Cand> out = new LinkedHashSet<>();
        for (Cand x : a) {
            boolean cut = b.stream().anyMatch(y -> y.type().fqn.equals(x.type().fqn)
                && (y.method() == null || y.method().equals(x.method())));
            if (!cut) out.add(x);
        }
        return out;
    }
    static List<String> splitTopOp(String expr, String op) {
        List<String> out = new ArrayList<>();
        int depth = 0, start = 0;
        boolean inStr = false;
        for (int i = 0; i + op.length() <= expr.length(); i++) {
            char c = expr.charAt(i);
            if (inStr) { if (c == '"') inStr = false; continue; }
            if (c == '"') inStr = true;
            else if (c == '(') depth++;
            else if (c == ')') depth--;
            else if (depth == 0 && expr.startsWith(op, i)) {
                out.add(expr.substring(start, i));
                start = i + op.length();
                i += op.length() - 1;
            }
        }
        out.add(expr.substring(start));
        return out.size() == 1 ? List.of(expr) : out;
    }

    // ---------- reflection ----------

    void emitReflection() {
        for (Scanner.TypeInfo t : sc.byFqn.values()) {
            if (!t.stereotyped) continue;
            for (Scanner.Method m : t.methods) emitReflectionIn(t, m);
        }
    }

    void emitReflectionIn(Scanner.TypeInfo t, Scanner.Method m) {
        String body = m.body();
        if (body == null || body.isBlank()) return;
        if (!body.contains("Class.forName") && !body.contains("getMethod")
                && !body.contains("getDeclaredMethod") && !body.contains("getField")
                && !body.contains("getDeclaredField") && !body.contains("newInstance")
                && !body.contains(".invoke(")) return;
        // class variables: Class<?> x = Class.forName("fqn") / x = SomeClass.class
        Map<String, String> classVars = new HashMap<>();
        Matcher cv = Pattern.compile(
            "(\\w+)\\s*=\\s*(?:Class\\.forName\\(\\s*\"([\\w.$]+)\"\\s*\\)|([\\w.]+)\\.class\\b)")
            .matcher(body);
        while (cv.find()) {
            String fqn = cv.group(2);
            if (fqn == null) {
                Scanner.TypeInfo target = resolveClassName(t, cv.group(3));
                fqn = target == null ? cv.group(3) : target.fqn;
            }
            classVars.put(cv.group(1), fqn);
        }
        // dynamic Class.forName: argument is not a plain literal
        Matcher dyn = Pattern.compile("Class\\.forName\\(\\s*([^\")][^)]*)\\)").matcher(body);
        while (dyn.find()) {
            String arg = dyn.group(1).trim();
            if (arg.startsWith("\"") && !arg.contains("+")) continue;
            String v = sc.evalString(arg, t);
            if (v != null && !v.contains("{") && v.contains(".")) {
                classVars.putIfAbsent("\0last", v);
                continue;
            }
            g.warnings.add("dynamic Class.forName in " + t.simple + "#" + m.name()
                + " (medium confidence, target not followed)");
        }
        // direct literal forName with no variable capture still counts as a touch
        Matcher direct = Pattern.compile("Class\\.forName\\(\\s*\"([\\w.$]+)\"\\s*\\)").matcher(body);
        Set<String> touched = new TreeSet<>();
        while (direct.find()) touched.add(direct.group(1));
        for (String fqn : touched)
            if (!classVars.containsValue(fqn))
                reflectEdge(t, m, fqn, "Class.forName", null);
        // method/field lookups on tracked class vars or literal chains
        Map<String, String[]> methodVars = new HashMap<>(); // var -> [fqn, methodName]
        Matcher look = Pattern.compile(
            "(?:(\\w+)\\s*=\\s*)?(\\w+|Class\\.forName\\(\\s*\"[\\w.$]+\"\\s*\\))\\."
            + "(getMethod|getDeclaredMethod|getField|getDeclaredField)\\(\\s*(\"[^\"]*\"|[^,)]+)")
            .matcher(body);
        while (look.find()) {
            String assignVar = look.group(1), recv = look.group(2), op = look.group(3);
            String nameArg = look.group(4).trim();
            String fqn = recv.startsWith("Class.forName")
                ? recv.substring(recv.indexOf('"') + 1, recv.lastIndexOf('"'))
                : classVars.get(recv);
            if (fqn == null) continue;
            if (!nameArg.startsWith("\"")) {
                g.warnings.add("dynamic " + op + " name in " + t.simple + "#" + m.name()
                    + " (medium confidence, target not followed)");
                continue;
            }
            String member = nameArg.substring(1, nameArg.length() - 1);
            boolean isMethod = op.contains("Method");
            reflectEdge(t, m, fqn, op + " \"" + member + "\"",
                isMethod ? methodKey(fqn, member) : null);
            if (assignVar != null && isMethod) methodVars.put(assignVar, new String[]{fqn, member});
        }
        // newInstance on tracked class var / constructor chain / literal chain
        Matcher ni = Pattern.compile(
            "(\\w+|Class\\.forName\\(\\s*\"[\\w.$]+\"\\s*\\))"
            + "(?:\\.getDeclaredConstructor\\([^)]*\\))?\\.newInstance\\s*\\(").matcher(body);
        while (ni.find()) {
            String recv = ni.group(1);
            String fqn = recv.startsWith("Class.forName")
                ? recv.substring(recv.indexOf('"') + 1, recv.lastIndexOf('"'))
                : classVars.get(recv);
            if (fqn != null) reflectEdge(t, m, fqn, "newInstance", null);
        }
        // Method.invoke: tracked origin already produced the edge; untracked is a warning
        Matcher inv = Pattern.compile("\\b(\\w+)\\.invoke\\s*\\(").matcher(body);
        while (inv.find()) {
            String recv = inv.group(1);
            if (methodVars.containsKey(recv)) {
                String[] origin = methodVars.get(recv);
                reflectEdge(t, m, origin[0], "invoke \"" + origin[1] + "\"",
                    methodKey(origin[0], origin[1]));
            } else if (Pattern.compile("\\bMethod\\s+" + recv + "\\b").matcher(body).find()
                    || Pattern.compile("\\bMethod\\s+" + recv + "\\b").matcher(m.params()).find()) {
                g.warnings.add("reflective invoke on untracked Method in " + t.simple
                    + "#" + m.name() + " (medium confidence, target not followed)");
            }
        }
    }

    Scanner.TypeInfo resolveClassName(Scanner.TypeInfo from, String name) {
        if (sc.byFqn.containsKey(name)) return sc.byFqn.get(name);
        return sc.resolve(from, name.substring(name.lastIndexOf('.') + 1));
    }

    String methodKey(String fqn, String member) {
        Scanner.TypeInfo target = sc.byFqn.get(fqn);
        if (target == null) return member;
        List<String> keys = target.methods.stream().filter(x -> x.name().equals(member))
            .map(Scanner.Method::key).distinct().toList();
        return keys.size() == 1 ? keys.get(0) : member;
    }

    void reflectEdge(Scanner.TypeInfo t, Scanner.Method m, String fqn,
                     String label, String toMethod) {
        if (fqn.equals(t.fqn)) return;
        Scanner.TypeInfo target = sc.byFqn.get(fqn);
        String conf = "high";
        if (target == null) {
            String simple = fqn.substring(fqn.lastIndexOf('.') + 1);
            Node n = g.node(fqn, "external", simple);
            n.confidence = "medium";
            n.attrs.putIfAbsent("via", "reflection");
            conf = "medium";
        } else if (!target.stereotyped) {
            Node n = g.node(target.fqn, target.kind, target.simple);
            n.attrs.putIfAbsent("file", target.file);
            n.attrs.putIfAbsent("via", "reflection");
        }
        g.edge(t.fqn, fqn, "reflects", label, conf, m.key(), toMethod);
    }
}

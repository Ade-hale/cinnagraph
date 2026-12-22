package dev.cinnagraph;

import java.io.*;
import java.lang.instrument.*;
import java.lang.reflect.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.ProtectionDomain;
import java.util.*;
import java.util.concurrent.atomic.*;

/**
 * Optional runtime layer, off unless the user asks for it:
 *
 *   java -javaagent:cinnagraph.jar=out=runtime.json -jar your-app.jar
 *   cinnagraph scan . --runtime runtime.json
 *
 * The agent never changes application behaviour. It registers a class-file
 * transformer that prepends one call — RuntimeAgent.onContext(this) — to
 * Spring's AbstractApplicationContext.refresh(), then, once the context is
 * active (and again from a shutdown hook), dumps runtime facts as JSON:
 * bean name -> actual/target class, proxy kind, advisors -> intercepted
 * methods, bean dependencies, active profiles. All Spring access is by
 * reflection; this jar has no Spring dependency. Every failure is silent
 * except for a warning file next to the output.
 */
public final class RuntimeAgent {
    // All mutable state lives in RuntimeState (bootstrap-loaded, single copy).

    public static void premain(String args, Instrumentation inst) { delegateToBootstrap(args, inst); }
    public static void agentmain(String args, Instrumentation inst) { delegateToBootstrap(args, inst); }

    /**
     * The injected bytecode resolves RuntimeAgent through the bootstrap
     * loader, so all agent state must live in the bootstrap copy of this
     * class. The copy the JVM first loads (app loader) only appends the jar
     * to the bootstrap search path and delegates.
     */
    static void delegateToBootstrap(String args, Instrumentation inst) {
        try {
            if (RuntimeAgent.class.getClassLoader() == null) { start(args, inst); return; }
            java.io.File jar = agentJar();
            if (jar != null) inst.appendToBootstrapClassLoaderSearch(new java.util.jar.JarFile(jar));
            Class<?> boot = Class.forName("dev.cinnagraph.RuntimeAgent", true, null);
            boot.getMethod("start", String.class, Instrumentation.class).invoke(null, args, inst);
        } catch (Throwable t) {
            try { RuntimeState.warnings.add("agent bootstrap delegation failed: " + t); writeWarning(); }
            catch (Throwable ignored) { /* silent */ }
        }
    }
    static java.io.File agentJar() {
        try {
            ProtectionDomain pd = RuntimeAgent.class.getProtectionDomain();
            if (pd != null && pd.getCodeSource() != null
                    && pd.getCodeSource().getLocation() != null) {
                java.io.File jar = new java.io.File(pd.getCodeSource().getLocation().toURI());
                if (jar.isFile()) return jar;
            }
        } catch (Throwable ignored) { /* fall through */ }
        return null;
    }

    public static void start(String args, Instrumentation inst) {
        try {
            RuntimeState.instrumentation = inst;
            if (args != null) {
                for (String part : args.split(";")) {
                    int eq = part.indexOf('=');
                    if (eq < 0) continue;
                    String k = part.substring(0, eq).trim(), v = part.substring(eq + 1).trim();
                    if (k.equals("out") && !v.isEmpty()) RuntimeState.outPath = v;
                    if (k.equals("delayMs")) {
                        try { RuntimeState.delayMs = Math.max(0, Long.parseLong(v)); }
                        catch (NumberFormatException ignored) { /* keep default */ }
                    }
                }
            }
            inst.addTransformer(new ContextTransformer(), false);
            Runtime.getRuntime().addShutdownHook(new Thread(RuntimeAgent::dump, "cinnagraph-dump"));
        } catch (Throwable t) {
            // An agent must never stop the application from starting.
            try { RuntimeState.warnings.add("agent start failed: " + t); writeWarning(); }
            catch (Throwable ignored) { /* nothing else we can do */ }
        }
    }

    /** Called from the injected bytecode at the top of refresh(). */
    public static void onContext(Object ctx) {
        if (Boolean.getBoolean("cinnagraph.agent.debug"))
            System.err.println("[cinnagraph-agent] onContext: " + ctx.getClass().getName()
                + " loader=" + RuntimeAgent.class.getClassLoader());
        try {
            RuntimeState.context = ctx;
            if (RuntimeState.dumpScheduled.compareAndSet(false, true)) {
                Thread t = new Thread(() -> {
                    try {
                        long deadline = System.currentTimeMillis() + 120_000;
                        while (System.currentTimeMillis() < deadline) {
                            Thread.sleep(25);
                            Object active = call(RuntimeState.context, "isActive");
                            if (Boolean.TRUE.equals(active)) break;
                        }
                        Thread.sleep(RuntimeState.delayMs);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    dump();
                }, "cinnagraph-runtime-dump");
                t.setDaemon(true);
                t.start();
            }
        } catch (Throwable ignored) { /* never disturb the application */ }
    }

    /** Called from injected bytecode at the top of finishRefresh():
     *  beans are instantiated and advisors are in place. */
    public static void onReady(Object ctx) {
        RuntimeState.context = ctx;
        Thread t = new Thread(() -> {
            try { Thread.sleep(RuntimeState.delayMs); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            dump();
        }, "cinnagraph-runtime-dump");
        t.setDaemon(true);
        t.start();
    }

    // ---------- transformer ----------

    public static final class ContextTransformer implements ClassFileTransformer {
        @Override
        public byte[] transform(ClassLoader loader, String className, Class<?> classBeingRedefined,
                                ProtectionDomain protectionDomain, byte[] classfileBuffer) {
            if (Boolean.getBoolean("cinnagraph.agent.debug")
                    && className != null && className.contains("ApplicationContext"))
                System.err.println("[cinnagraph-agent] transform candidate: " + className);
            if (!"org/springframework/context/support/AbstractApplicationContext".equals(className))
                return null;
            try {
                return injectOnContext(injectOnContext(classfileBuffer, "refresh", "onContext"), "finishRefresh", "onReady");
            } catch (Throwable t) {
                RuntimeState.warnings.add("could not instrument AbstractApplicationContext: " + t);
                return null; // unmodified class: application runs exactly as before
            }
        }
    }

    /**
     * Prepend `aload_0; invokestatic RuntimeAgent.onContext(Object)` to
     * refresh()V. Inserting exactly 4 bytes keeps tableswitch/lookupswitch
     * padding valid; branch operands are relative and unchanged except
     * branches back to offset 0, exception/line/local tables shift by 4,
     * and the first stack-map frame's delta grows by 4.
     */
    static byte[] injectOnContext(byte[] cf, String targetMethod, String callback) throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(cf));
        if (in.readInt() != 0xCAFEBABE) throw new IOException("not a class file");
        int minor = in.readUnsignedShort(), major = in.readUnsignedShort();
        int cpCount = in.readUnsignedShort();
        List<String> utf8 = new ArrayList<>(Collections.nCopies(cpCount, null));
        ByteArrayOutputStream cpBytes = new ByteArrayOutputStream();
        for (int i = 1; i < cpCount; i++) {
            int tag = in.readUnsignedByte();
            cpBytes.write(tag);
            switch (tag) {
                case 1 -> {
                    int len = in.readUnsignedShort();
                    byte[] b = in.readNBytes(len);
                    cpBytes.write(len >>> 8); cpBytes.write(len); cpBytes.write(b);
                    utf8.set(i, new String(b, StandardCharsets.UTF_8));
                }
                case 3, 4 -> cpBytes.write(in.readNBytes(4));
                case 5, 6 -> { cpBytes.write(in.readNBytes(8)); i++; }
                case 7, 8, 16, 19, 20 -> cpBytes.write(in.readNBytes(2));
                case 9, 10, 11, 12, 17, 18 -> cpBytes.write(in.readNBytes(4));
                case 15 -> cpBytes.write(in.readNBytes(3));
                default -> throw new IOException("unknown constant pool tag " + tag);
            }
        }
        byte[] rest = in.readAllBytes();
        // append 4 constant-pool entries: Utf8 class, Class, NameAndType(+2 Utf8), Methodref
        // indices: cpCount .. cpCount+5
        int iClassName = cpCount, iClass = cpCount + 1, iName = cpCount + 2,
            iDesc = cpCount + 3, iNat = cpCount + 4, iRef = cpCount + 5;
        ByteArrayOutputStream extra = new ByteArrayOutputStream();
        DataOutputStream ex = new DataOutputStream(extra);
        writeUtf8(ex, "dev/cinnagraph/RuntimeAgent");
        ex.writeByte(7); ex.writeShort(iClassName);
        writeUtf8(ex, callback);
        writeUtf8(ex, "(Ljava/lang/Object;)V");
        ex.writeByte(12); ex.writeShort(iName); ex.writeShort(iDesc);
        ex.writeByte(10); ex.writeShort(iClass); ex.writeShort(iNat);
        ex.flush();

        byte[] patchedRest = patchRefresh(rest, utf8, iRef, targetMethod);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        DataOutputStream o = new DataOutputStream(out);
        o.writeInt(0xCAFEBABE); o.writeShort(minor); o.writeShort(major);
        o.writeShort(cpCount + 6);
        o.write(cpBytes.toByteArray());
        o.write(extra.toByteArray());
        o.write(patchedRest);
        o.flush();
        return out.toByteArray();
    }

    static void writeUtf8(DataOutputStream o, String s) throws IOException {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        o.writeByte(1); o.writeShort(b.length); o.write(b);
    }

    /** Walk access/this/super/interfaces/fields/methods; patch refresh()V Code. */
    static byte[] patchRefresh(byte[] rest, List<String> utf8, int iRef, String targetMethod)
            throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(rest));
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        DataOutputStream o = new DataOutputStream(buf);
        o.write(in.readNBytes(6)); // access, this, super
        int ifaces = in.readUnsignedShort(); o.writeShort(ifaces);
        o.write(in.readNBytes(ifaces * 2));
        copyMembers(in, o, utf8, iRef, false, targetMethod);
        boolean[] patched = {false};
        copyMembers(in, o, utf8, iRef, true, patched, targetMethod);
        o.write(in.readAllBytes()); // class attributes
        o.flush();
        if (!patched[0]) throw new IOException(targetMethod + "()V not found");
        return buf.toByteArray();
    }
    static void copyMembers(DataInputStream in, DataOutputStream o, List<String> utf8,
                            int iRef, boolean methods, String targetMethod) throws IOException {
        copyMembers(in, o, utf8, iRef, methods, new boolean[1], targetMethod);
    }
    static void copyMembers(DataInputStream in, DataOutputStream o, List<String> utf8,
                            int iRef, boolean methods, boolean[] patched,
                            String targetMethod) throws IOException {
        int count = in.readUnsignedShort(); o.writeShort(count);
        for (int i = 0; i < count; i++) {
            int access = in.readUnsignedShort(), nameIdx = in.readUnsignedShort(),
                descIdx = in.readUnsignedShort();
            o.writeShort(access); o.writeShort(nameIdx); o.writeShort(descIdx);
            boolean isRefresh = methods && nameIdx < utf8.size() && descIdx < utf8.size()
                && targetMethod.equals(utf8.get(nameIdx)) && "()V".equals(utf8.get(descIdx));
            int attrs = in.readUnsignedShort(); o.writeShort(attrs);
            for (int a = 0; a < attrs; a++) {
                int attrName = in.readUnsignedShort();
                int attrLen = in.readInt();
                byte[] attrBody = in.readNBytes(attrLen);
                if (isRefresh && attrName < utf8.size() && "Code".equals(utf8.get(attrName))) {
                    attrBody = patchCode(attrBody, utf8, iRef);
                    patched[0] = true;
                }
                o.writeShort(attrName); o.writeInt(attrBody.length); o.write(attrBody);
            }
        }
    }

    static byte[] patchCode(byte[] codeAttr, List<String> utf8, int iRef) throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(codeAttr));
        int maxStack = in.readUnsignedShort(), maxLocals = in.readUnsignedShort();
        int codeLen = in.readInt();
        byte[] code = in.readNBytes(codeLen);
        int exCount = in.readUnsignedShort();
        int[][] exTable = new int[exCount][4];
        for (int i = 0; i < exCount; i++)
            for (int j = 0; j < 4; j++) exTable[i][j] = in.readUnsignedShort();
        int attrs = in.readUnsignedShort();
        List<Object[]> attrList = new ArrayList<>(); // [nameIdx, body]
        for (int a = 0; a < attrs; a++) {
            int nameIdx = in.readUnsignedShort();
            int len = in.readInt();
            attrList.add(new Object[]{nameIdx, in.readNBytes(len)});
        }
        byte[] newCode = new byte[codeLen + 4];
        newCode[0] = 0x2a; // aload_0
        newCode[1] = (byte) 0xb8; // invokestatic
        newCode[2] = (byte) (iRef >>> 8);
        newCode[3] = (byte) iRef;
        System.arraycopy(code, 0, newCode, 4, codeLen);
        fixBranchesToZero(newCode, 4);
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        DataOutputStream o = new DataOutputStream(buf);
        o.writeShort(Math.max(maxStack, 1)); o.writeShort(maxLocals);
        o.writeInt(newCode.length); o.write(newCode);
        o.writeShort(exCount);
        for (int[] e : exTable) {
            o.writeShort(e[0] + 4); o.writeShort(e[1] + 4);
            o.writeShort(e[2] + 4); o.writeShort(e[3]);
        }
        o.writeShort(attrs);
        for (Object[] attr : attrList) {
            int nameIdx = (Integer) attr[0];
            byte[] body = (byte[]) attr[1];
            String name = nameIdx < utf8.size() ? utf8.get(nameIdx) : null;
            if ("LineNumberTable".equals(name)) body = shiftTable(body, 4, 4, 0);
            else if ("LocalVariableTable".equals(name) || "LocalVariableTypeTable".equals(name))
                body = shiftTable(body, 10, 4, 2);
            else if ("StackMapTable".equals(name)) body = shiftStackMap(body, 4);
            o.writeShort(nameIdx); o.writeInt(body.length); o.write(body);
        }
        o.flush();
        return buf.toByteArray();
    }

    /** Table of u2 count + fixed-size entries; shift the start_pc field by delta.
     *  For local-variable tables the length field (second u2) is untouched. */
    static byte[] shiftTable(byte[] body, int entrySize, int delta, int secondFieldAdjust)
            throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(body));
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        DataOutputStream o = new DataOutputStream(buf);
        int count = in.readUnsignedShort(); o.writeShort(count);
        for (int i = 0; i < count; i++) {
            byte[] entry = in.readNBytes(entrySize);
            int start = ((entry[0] & 0xff) << 8) | (entry[1] & 0xff);
            start += delta;
            entry[0] = (byte) (start >>> 8); entry[1] = (byte) start;
            o.write(entry);
        }
        o.write(in.readAllBytes());
        o.flush();
        return buf.toByteArray();
    }

    static byte[] shiftStackMap(byte[] body, int delta) throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(body));
        int count = in.readUnsignedShort();
        List<Object[]> frames = new ArrayList<>(); // [kind, delta, payloadBytes]
        for (int i = 0; i < count; i++) {
            int type = in.readUnsignedByte();
            if (type <= 63) frames.add(new Object[]{"same", type, new byte[0]});
            else if (type <= 127) frames.add(new Object[]{"same1", type - 64, readVerification(in)});
            else if (type == 247) {
                int d = in.readUnsignedShort();
                frames.add(new Object[]{"same1", d, readVerification(in)});
            } else if (type >= 248 && type <= 250)
                frames.add(new Object[]{"chop" + (251 - type), in.readUnsignedShort(), new byte[0]});
            else if (type == 251) frames.add(new Object[]{"same", in.readUnsignedShort(), new byte[0]});
            else if (type >= 252 && type <= 254) {
                int d = in.readUnsignedShort();
                ByteArrayOutputStream payload = new ByteArrayOutputStream();
                for (int k = 0; k < type - 251; k++) payload.write(readVerification(in));
                frames.add(new Object[]{"append" + (type - 251), d, payload.toByteArray()});
            } else if (type == 255) {
                int d = in.readUnsignedShort();
                ByteArrayOutputStream payload = new ByteArrayOutputStream();
                DataOutputStream po = new DataOutputStream(payload);
                int locals = in.readUnsignedShort(); po.writeShort(locals);
                for (int k = 0; k < locals; k++) po.write(readVerification(in));
                int stack = in.readUnsignedShort(); po.writeShort(stack);
                for (int k = 0; k < stack; k++) po.write(readVerification(in));
                po.flush();
                frames.add(new Object[]{"full", d, payload.toByteArray()});
            } else throw new IOException("bad stack map frame type " + type);
        }
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        DataOutputStream o = new DataOutputStream(buf);
        o.writeShort(count);
        for (int i = 0; i < frames.size(); i++) {
            String kind = (String) frames.get(i)[0];
            int d = (Integer) frames.get(i)[1] + (i == 0 ? delta : 0);
            byte[] payload = (byte[]) frames.get(i)[2];
            switch (kind) {
                case "same" -> { if (d <= 63) o.writeByte(d); else { o.writeByte(251); o.writeShort(d); } }
                case "same1" -> {
                    if (d <= 63) o.writeByte(64 + d);
                    else { o.writeByte(247); o.writeShort(d); }
                    o.write(payload);
                }
                case "full" -> { o.writeByte(255); o.writeShort(d); o.write(payload); }
                default -> {
                    if (kind.startsWith("chop")) {
                        o.writeByte(251 - Integer.parseInt(kind.substring(4)));
                        o.writeShort(d);
                    } else { // appendN
                        o.writeByte(251 + Integer.parseInt(kind.substring(6)));
                        o.writeShort(d); o.write(payload);
                    }
                }
            }
        }
        o.flush();
        return buf.toByteArray();
    }
    static byte[] readVerification(DataInputStream in) throws IOException {
        int tag = in.readUnsignedByte();
        if (tag == 7 || tag == 8) {
            byte[] rest = in.readNBytes(2);
            return new byte[]{(byte) tag, rest[0], rest[1]};
        }
        return new byte[]{(byte) tag};
    }

    /** Branch operands are relative; only branches whose target was offset 0
     *  (the old first instruction) must move to offset 4. */
    static void fixBranchesToZero(byte[] code, int shift) throws IOException {
        int pc = shift;
        while (pc < code.length) {
            int op = code[pc] & 0xff;
            int len = opcodeLength(code, pc);
            if (op >= 0x99 && op <= 0xa8 || op == 0xc6 || op == 0xc7) {
                int off = (short) (((code[pc + 1] & 0xff) << 8) | (code[pc + 2] & 0xff));
                if (pc - shift + off == 0) {
                    off += shift;
                    code[pc + 1] = (byte) (off >>> 8); code[pc + 2] = (byte) off;
                }
            } else if (op == 0xc8 || op == 0xc9) {
                int off = ((code[pc + 1] & 0xff) << 24) | ((code[pc + 2] & 0xff) << 16)
                    | ((code[pc + 3] & 0xff) << 8) | (code[pc + 4] & 0xff);
                if (pc - shift + off == 0) {
                    off += shift;
                    code[pc + 1] = (byte) (off >>> 24); code[pc + 2] = (byte) (off >>> 16);
                    code[pc + 3] = (byte) (off >>> 8); code[pc + 4] = (byte) off;
                }
            } else if (op == 0xaa || op == 0xab) {
                int pad = (4 - ((pc - shift + 1) % 4)) % 4;
                int base = pc + 1 + pad;
                fixSwitchOffset(code, base, pc, shift);
                if (op == 0xaa) {
                    int low = readInt(code, base + 4), high = readInt(code, base + 8);
                    for (int k = 0; k <= high - low; k++)
                        fixSwitchOffset(code, base + 12 + k * 4, pc, shift);
                } else {
                    int pairs = readInt(code, base + 4);
                    for (int k = 0; k < pairs; k++)
                        fixSwitchOffset(code, base + 8 + k * 8 + 4, pc, shift);
                }
            }
            if (len <= 0) throw new IOException("bad opcode at " + pc);
            pc += len;
        }
    }
    static void fixSwitchOffset(byte[] code, int at, int switchPc, int shift) {
        int off = readInt(code, at);
        if (switchPc - shift + off == 0) {
            off += shift;
            code[at] = (byte) (off >>> 24); code[at + 1] = (byte) (off >>> 16);
            code[at + 2] = (byte) (off >>> 8); code[at + 3] = (byte) off;
        }
    }
    static int readInt(byte[] b, int at) {
        return ((b[at] & 0xff) << 24) | ((b[at + 1] & 0xff) << 16)
            | ((b[at + 2] & 0xff) << 8) | (b[at + 3] & 0xff);
    }
    static int opcodeLength(byte[] code, int pc) {
        int op = code[pc] & 0xff;
        if (op == 0xaa) {
            int pad = (4 - ((pc - 4 + 1) % 4)) % 4;
            int base = pc + 1 + pad;
            int low = readInt(code, base + 4), high = readInt(code, base + 8);
            return 1 + pad + 12 + Math.max(0, high - low + 1) * 4;
        }
        if (op == 0xab) {
            int pad = (4 - ((pc - 4 + 1) % 4)) % 4;
            int base = pc + 1 + pad;
            return 1 + pad + 8 + readInt(code, base + 4) * 8;
        }
        if (op == 0xc4) { // wide
            int sub = code[pc + 1] & 0xff;
            return sub == 0x84 ? 6 : 4;
        }
        return OPCODE_LENGTHS[op];
    }
    // JVM opcode lengths (0 = variable, handled above)
    static final int[] OPCODE_LENGTHS = buildOpcodeLengths();
    static int[] buildOpcodeLengths() {
        int[] l = new int[256];
        Arrays.fill(l, 1);
        for (int op : new int[]{0x10, 0x12, 0x15, 0x16, 0x17, 0x18, 0x19, 0x36, 0x37, 0x38,
                0x39, 0x3a, 0xa9, 0xbc}) l[op] = 2;
        for (int op : new int[]{0x11, 0x13, 0x14, 0x84, 0x99, 0x9a, 0x9b, 0x9c, 0x9d, 0x9e,
                0x9f, 0xa0, 0xa1, 0xa2, 0xa3, 0xa4, 0xa5, 0xa6, 0xa7, 0xa8, 0xb2, 0xb3, 0xb4,
                0xb5, 0xb6, 0xb7, 0xb8, 0xbb, 0xbd, 0xc0, 0xc1, 0xc6, 0xc7}) l[op] = 3;
        l[0xc5] = 4; // multianewarray
        for (int op : new int[]{0xb9, 0xba, 0xc8, 0xc9}) l[op] = 5;
        l[0xaa] = 0; l[0xab] = 0; l[0xc4] = 0;
        return l;
    }

    // ---------- dump ----------

    static synchronized void dump() {
        // The shutdown-hook dump must not overwrite the good dump taken
        // while the context was active with post-close emptiness.
        if (RuntimeState.dumped.get()) {
            Object ctx = RuntimeState.context;
            if (ctx == null || !Boolean.TRUE.equals(call(ctx, "isActive"))) return;
        }
        try {
            String json = buildJson();
            Path out = Path.of(RuntimeState.outPath).toAbsolutePath();
            if (out.getParent() != null) Files.createDirectories(out.getParent());
            Path tmp = out.resolveSibling(out.getFileName() + ".tmp");
            Files.writeString(tmp, json);
            try {
                Files.move(tmp, out, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, out, StandardCopyOption.REPLACE_EXISTING);
            }
            RuntimeState.dumped.set(true);
        } catch (Throwable t) {
            RuntimeState.warnings.add("runtime dump failed: " + t);
            writeWarning();
        }
    }
    static void writeWarning() {
        try {
            Path out = Path.of(RuntimeState.outPath).toAbsolutePath();
            if (out.getParent() != null) Files.createDirectories(out.getParent());
            Files.writeString(out.resolveSibling(out.getFileName() + ".warning.txt"),
                String.join("\n", RuntimeState.warnings) + "\n");
        } catch (Throwable ignored) { /* silent by design */ }
    }

    static String buildJson() {
        List<String> warnings = new ArrayList<>(RuntimeState.warnings);
        StringBuilder b = new StringBuilder();
        b.append("{\n  \"tool\": \"cinnagraph\", \"runtimeVersion\": 1, \"generatedAt\": ")
         .append(System.currentTimeMillis());
        Object ctx = RuntimeState.context;
        List<Map<String, String>> beans = new ArrayList<>();
        List<String[]> intercepts = new ArrayList<>(); // aspect, target, method
        Map<String, List<String>> dependencies = new TreeMap<>();
        List<String> profiles = new ArrayList<>();
        if (ctx == null) {
            warnings.add("no Spring ApplicationContext seen (non-Spring app, or context "
                + "created before the agent attached); only loaded proxy classes are reported");
        } else {
            try { collectFromContext(ctx, beans, intercepts, dependencies, profiles, warnings); }
            catch (Throwable t) { warnings.add("context inspection failed: " + t); }
        }
        b.append(",\n  \"activeProfiles\": ").append(jsonArray(profiles));
        b.append(",\n  \"beans\": [");
        for (int i = 0; i < beans.size(); i++) {
            if (i > 0) b.append(", ");
            b.append(jsonObject(beans.get(i)));
        }
        b.append("],\n  \"intercepts\": [");
        for (int i = 0; i < intercepts.size(); i++) {
            if (i > 0) b.append(", ");
            String[] x = intercepts.get(i);
            b.append("{\"aspectClass\": \"").append(esc(x[0]))
             .append("\", \"targetClass\": \"").append(esc(x[1]))
             .append("\", \"method\": \"").append(esc(x[2])).append("\"}");
        }
        b.append("],\n  \"dependencies\": {");
        int di = 0;
        for (var e : dependencies.entrySet()) {
            if (di++ > 0) b.append(", ");
            b.append('"').append(esc(e.getKey())).append("\": ").append(jsonArray(e.getValue()));
        }
        b.append("},\n  \"loadedProxies\": ").append(jsonArray(loadedProxies()));
        b.append(",\n  \"warnings\": ").append(jsonArray(warnings));
        b.append("\n}\n");
        return b.toString();
    }

    static void collectFromContext(Object ctx, List<Map<String, String>> beans,
            List<String[]> intercepts, Map<String, List<String>> dependencies,
            List<String> profiles, List<String> warnings) throws Exception {
        Object env = call(ctx, "getEnvironment");
        Object profs = env == null ? null : call(env, "getActiveProfiles");
        if (profs instanceof String[] arr) profiles.addAll(List.of(arr));
        Object factory = call(ctx, "getBeanFactory");
        Object namesObj = factory == null ? call(ctx, "getBeanDefinitionNames")
            : call(factory, "getBeanDefinitionNames");
        String[] names = namesObj instanceof String[] arr ? arr : new String[0];
        Map<?, ?> singletons = singletonObjects(factory);
        Set<String> interceptSeen = new HashSet<>();
        int cap = Math.min(names.length, 10_000);
        for (int i = 0; i < cap; i++) {
            String name = names[i];
            Map<String, String> bean = new LinkedHashMap<>();
            bean.put("name", name);
            Object def = factory == null ? null : call(factory, "getBeanDefinition", name);
            String defClass = def == null ? null : str(call(def, "getBeanClassName"));
            if (defClass != null) bean.put("className", defClass);
            String scope = def == null ? null : str(call(def, "getScope"));
            if (scope != null && !scope.isBlank()) bean.put("scope", scope);
            Object instance = singletons.get(name);
            bean.put("instantiated", instance != null ? "true" : "false");
            if (instance != null) {
                Class<?> actual = instance.getClass();
                bean.put("actualClass", actual.getName());
                String proxy = Proxy.isProxyClass(actual) ? "jdk"
                    : actual.getName().contains("$$") ? "cglib" : "none";
                bean.put("proxy", proxy);
                Class<?> target = targetClass(instance);
                if (target != null) bean.put("targetClass", target.getName());
                collectAdvisors(instance, target, intercepts, interceptSeen);
            }
            beans.add(bean);
            if (factory != null) {
                try {
                    Object deps = call(factory, "getDependenciesForBean", name);
                    if (deps instanceof String[] arr && arr.length > 0)
                        dependencies.put(name, List.of(arr));
                } catch (Throwable ignored) { /* dependency view is best-effort */ }
            }
        }
        if (names.length > cap) warnings.add("bean list truncated at " + cap);
    }

    static Map<?, ?> singletonObjects(Object factory) {
        for (Object o = factory; o != null; o = call(o, "getParentBeanFactory")) {
            Object map = field(o, "singletonObjects");
            if (map instanceof Map<?, ?> m && !m.isEmpty()) return m;
            if (call(o, "getParentBeanFactory") == null) break;
        }
        return Map.of();
    }

    static Class<?> targetClass(Object instance) {
        try {
            if (implementsInterface(instance.getClass(), "org.springframework.aop.framework.Advised")) {
                Object source = call(instance, "getTargetSource");
                Object tc = source == null ? null : call(source, "getTargetClass");
                if (tc instanceof Class<?> c) return c;
            }
        } catch (Throwable ignored) { /* fall through */ }
        Class<?> actual = instance.getClass();
        if (actual.getName().contains("$$") && actual.getSuperclass() != null
                && actual.getSuperclass() != Object.class)
            return actual.getSuperclass();
        return Proxy.isProxyClass(actual) ? null : actual;
    }

    static void collectAdvisors(Object instance, Class<?> target,
            List<String[]> intercepts, Set<String> seen) {
        if (target == null || intercepts.size() > 20_000) return;
        try {
            if (!implementsInterface(instance.getClass(), "org.springframework.aop.framework.Advised"))
                return;
            Object advisors = call(instance, "getAdvisors");
            if (!(advisors instanceof Object[] arr)) return;
            for (Object advisor : arr) {
                String aspect = aspectClassOf(call(advisor, "getAdvice"));
                if (aspect == null) continue;
                Object pointcut = call(advisor, "getPointcut");
                Object classFilter = pointcut == null ? null : call(pointcut, "getClassFilter");
                Object matcher = pointcut == null ? null : call(pointcut, "getMethodMatcher");
                if (classFilter != null
                        && !Boolean.TRUE.equals(call(classFilter, "matches", target))) continue;
                for (Method m : target.getMethods()) {
                    if (m.getDeclaringClass() == Object.class) continue;
                    boolean hit = matcher == null
                        || Boolean.TRUE.equals(call(matcher, "matches", m, target));
                    if (!hit) continue;
                    String key = aspect + "|" + target.getName() + "|" + m.getName()
                        + "/" + m.getParameterCount();
                    if (seen.add(key))
                        intercepts.add(new String[]{aspect, target.getName(),
                            m.getName() + "/" + m.getParameterCount()});
                }
            }
        } catch (Throwable ignored) { /* advisor view is best-effort */ }
    }

    /** @Aspect advice objects wrap the aspect instance; unwrap when possible. */
    static String aspectClassOf(Object advice) {
        if (advice == null) return null;
        try {
            Object factory = call(advice, "getAspectInstanceFactory");
            Object instance = factory == null ? null : call(factory, "getAspectInstance");
            if (instance != null) return instance.getClass().getName();
        } catch (Throwable ignored) { /* fall through */ }
        String name = advice.getClass().getName();
        // framework advice (tx/cache/async) is not a user aspect; keep it, the
        // merge layer decides what to do with classes outside the static graph
        return name;
    }

    static List<String> loadedProxies() {
        List<String> out = new ArrayList<>();
        Instrumentation inst = RuntimeState.instrumentation;
        if (inst == null) return out;
        try {
            for (Class<?> c : inst.getAllLoadedClasses()) {
                String n = c.getName();
                if (Proxy.isProxyClass(c) || n.contains("$$SpringCGLIB$$")
                        || n.contains("$$EnhancerBySpringCGLIB$$")) {
                    out.add(n);
                    if (out.size() >= 1000) break;
                }
            }
        } catch (Throwable ignored) { /* best-effort */ }
        Collections.sort(out);
        return out;
    }

    // ---------- reflection helpers (never throw into the application) ----------

    static Object call(Object target, String method, Object... args) {
        if (target == null) return null;
        try {
            for (Class<?> c = target.getClass(); c != null; c = c.getSuperclass()) {
                for (Method m : c.getDeclaredMethods()) {
                    if (!m.getName().equals(method) || m.getParameterCount() != args.length)
                        continue;
                    boolean ok = true;
                    Class<?>[] pts = m.getParameterTypes();
                    for (int i = 0; i < args.length; i++)
                        if (args[i] != null && !wrap(pts[i]).isInstance(args[i])) { ok = false; break; }
                    if (!ok) continue;
                    m.setAccessible(true);
                    return m.invoke(target, args);
                }
            }
        } catch (Throwable ignored) { /* best-effort */ }
        return null;
    }
    static Class<?> wrap(Class<?> c) {
        if (!c.isPrimitive()) return c;
        if (c == boolean.class) return Boolean.class;
        if (c == int.class) return Integer.class;
        if (c == long.class) return Long.class;
        return c;
    }
    static Object field(Object target, String name) {
        if (target == null) return null;
        try {
            for (Class<?> c = target.getClass(); c != null; c = c.getSuperclass()) {
                try {
                    Field f = c.getDeclaredField(name);
                    f.setAccessible(true);
                    return f.get(target);
                } catch (NoSuchFieldException ignored) { /* keep walking up */ }
            }
        } catch (Throwable ignored) { /* best-effort */ }
        return null;
    }
    static boolean implementsInterface(Class<?> c, String iface) {
        Deque<Class<?>> dq = new ArrayDeque<>();
        dq.add(c);
        Set<Class<?>> seen = new HashSet<>();
        while (!dq.isEmpty()) {
            Class<?> cur = dq.poll();
            if (cur == null || !seen.add(cur)) continue;
            if (cur.getName().equals(iface)) return true;
            dq.addAll(List.of(cur.getInterfaces()));
            if (cur.getSuperclass() != null) dq.add(cur.getSuperclass());
        }
        return false;
    }
    static String str(Object o) { return o == null ? null : String.valueOf(o); }

    static String esc(String s) {
        StringBuilder b = new StringBuilder();
        for (char c : s.toCharArray()) {
            switch (c) {
                case '"' -> b.append("\\\"");
                case '\\' -> b.append("\\\\");
                case '\n' -> b.append("\\n");
                case '\r' -> b.append("\\r");
                case '\t' -> b.append("\\t");
                default -> { if (c < 0x20) b.append(String.format("\\u%04x", (int) c)); else b.append(c); }
            }
        }
        return b.toString();
    }
    static String jsonArray(List<String> items) {
        StringBuilder b = new StringBuilder("[");
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) b.append(", ");
            b.append('"').append(esc(items.get(i))).append('"');
        }
        return b.append(']').toString();
    }
    static String jsonObject(Map<String, String> map) {
        StringBuilder b = new StringBuilder("{");
        int i = 0;
        for (var e : map.entrySet()) {
            if (i++ > 0) b.append(", ");
            b.append('"').append(esc(e.getKey())).append("\": \"")
             .append(esc(e.getValue())).append('"');
        }
        return b.append('}').toString();
    }
}

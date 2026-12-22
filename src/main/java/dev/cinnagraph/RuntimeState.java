package dev.cinnagraph;

import java.lang.instrument.Instrumentation;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Shared agent state. This class is only ever loaded by the bootstrap
 * classloader (the agent jar is appended to the bootstrap search path
 * before anything references it), so the app-loader copy of RuntimeAgent
 * that the JVM loads for premain, the bootstrap copy that registers the
 * transformer, and the injected bytecode in Spring's refresh() all see
 * the same fields. RuntimeAgent itself exists in two copies; state must
 * not live there.
 */
public final class RuntimeState {
    public static volatile String outPath = "cinnagraph-runtime.json";
    public static volatile long delayMs = 0;
    public static volatile Object context;
    public static volatile Instrumentation instrumentation;
    public static final AtomicBoolean dumpScheduled = new AtomicBoolean();
    public static final AtomicBoolean dumped = new AtomicBoolean();
    public static final List<String> warnings =
        Collections.synchronizedList(new ArrayList<>());
    private RuntimeState() {}
}

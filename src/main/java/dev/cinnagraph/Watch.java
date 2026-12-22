package dev.cinnagraph;

import java.io.*;
import java.nio.file.*;
import java.util.*;

/**
 * `scan --watch`: initial scan, then re-scan (debounced) whenever a source
 * file changes, rewriting graph.json / graph.html in the output directory.
 * Only files the scanner reads count (.java/.kt/.xml/.yml/.yaml/.properties);
 * .git, target, build, src/test, --exclude dirs and the output directory
 * itself never trigger a rescan, so writing the graph cannot loop.
 */
final class Watch {
    static final Set<String> SOURCE_EXT = Set.of(
        ".java", ".kt", ".xml", ".yml", ".yaml", ".properties");
    static final Set<String> SKIP_DIRS = Set.of(".git", "target", "build", "node_modules");

    /** Would a change to p (absolute or root-relative) affect the graph? */
    static boolean relevant(Path root, Path out, Path p, Set<String> excludes) {
        Path absRoot = root.toAbsolutePath().normalize();
        Path abs = p.isAbsolute() ? p.normalize() : absRoot.resolve(p).normalize();
        if (!abs.startsWith(absRoot)) return false;
        Path absOut = out.toAbsolutePath().normalize();
        if (abs.startsWith(absOut) && !absOut.equals(absRoot)) return false;
        Path rel = absRoot.relativize(abs);
        String name = rel.getFileName() == null ? "" : rel.getFileName().toString();
        boolean ext = SOURCE_EXT.stream().anyMatch(name::endsWith);
        if (!ext) return false;
        for (int i = 0; i < rel.getNameCount() - 1; i++) {
            String seg = rel.getName(i).toString();
            if (SKIP_DIRS.contains(seg)) return false;
            if (seg.equals("src") && i + 1 < rel.getNameCount() - 1
                    && rel.getName(i + 1).toString().equals("test")) return false;
        }
        String relStr = rel.toString().replace('\\', '/');
        for (String ex : excludes) {
            String e = ex.replace('\\', '/');
            if (relStr.equals(e) || relStr.startsWith(e + "/")) return false;
            for (String seg : relStr.split("/")) if (seg.equals(e)) return false;
        }
        return true;
    }

    static boolean skippableDir(Path root, Path out, Path dir, Set<String> excludes) {
        Path absRoot = root.toAbsolutePath().normalize();
        Path abs = dir.toAbsolutePath().normalize();
        if (abs.equals(absRoot)) return false;
        Path absOut = out.toAbsolutePath().normalize();
        if (abs.startsWith(absOut) && !absOut.equals(absRoot)) return true;
        String name = abs.getFileName() == null ? "" : abs.getFileName().toString();
        if (SKIP_DIRS.contains(name)) return true;
        // a source file inside would not be relevant -> don't register
        return !relevant(root, out, abs.resolve("Probe.java"), excludes);
    }

    private static void registerTree(WatchService ws, Map<WatchKey, Path> keys,
                                     Path root, Path out, Set<String> excludes)
            throws IOException {
        Files.walk(root)
            .filter(Files::isDirectory)
            .filter(d -> !Files.isSymbolicLink(d))
            .filter(d -> !skippableDir(root, out, d, excludes))
            .forEach(d -> {
                try {
                    WatchKey k = d.register(ws,
                        StandardWatchEventKinds.ENTRY_CREATE,
                        StandardWatchEventKinds.ENTRY_MODIFY,
                        StandardWatchEventKinds.ENTRY_DELETE);
                    keys.put(k, d);
                } catch (IOException ignored) { /* dir vanished mid-walk */ }
            });
    }

    /**
     * Watch until interrupted, or until maxRescans rescans have run
     * (maxRescans <= 0 means forever). Returns the number of rescans.
     * Registration happens before the initial scan so no change is missed.
     */
    static int watch(Path root, Path out, Set<String> excludes,
                     long debounceMs, int maxRescans, PrintStream log)
            throws IOException, InterruptedException {
        try (WatchService ws = FileSystems.getDefault().newWatchService()) {
            Map<WatchKey, Path> keys = new HashMap<>();
            registerTree(ws, keys, root, out, excludes);
            Main.writeGraph(root, out, excludes, log);
            log.println("watching " + root + " (debounce " + debounceMs
                + " ms; Ctrl-C to stop)");
            log.flush();
            int rescans = 0;
            while (maxRescans <= 0 || rescans < maxRescans) {
                boolean changed = awaitChange(ws, keys, root, out, excludes, debounceMs);
                if (!changed) continue;
                rescans++;
                try {
                    Main.writeGraph(root, out, excludes, log);
                    log.println("rescanned (" + rescans + ")");
                } catch (IOException e) {
                    log.println("rescan failed, still watching: " + e.getMessage());
                }
                log.flush();
            }
            return rescans;
        }
    }

    /** Block for the first relevant change, then keep draining events until
     *  the tree has been quiet for debounceMs (one burst = one rescan). */
    private static boolean awaitChange(WatchService ws, Map<WatchKey, Path> keys,
                                       Path root, Path out, Set<String> excludes,
                                       long debounceMs)
            throws IOException, InterruptedException {
        boolean relevant = false;
        long quietDeadline = -1;
        while (true) {
            WatchKey key = relevant
                ? ws.poll(Math.max(1, quietDeadline - System.currentTimeMillis()),
                          java.util.concurrent.TimeUnit.MILLISECONDS)
                : ws.take();
            if (key == null) return true; // quiet for debounceMs
            Path dir = keys.get(key);
            for (WatchEvent<?> ev : key.pollEvents()) {
                if (ev.kind() == StandardWatchEventKinds.OVERFLOW) {
                    relevant = true;
                    continue;
                }
                if (dir == null || !(ev.context() instanceof Path name)) continue;
                Path p = dir.resolve(name);
                if (ev.kind() == StandardWatchEventKinds.ENTRY_CREATE
                        && Files.isDirectory(p) && !Files.isSymbolicLink(p)
                        && !skippableDir(root, out, p, excludes)) {
                    registerTree(ws, keys, p, out, excludes);
                    relevant = true; // new dir may already contain sources
                } else if (relevant(root, out, p, excludes)) {
                    relevant = true;
                }
            }
            if (!key.reset()) keys.remove(key);
            if (relevant) quietDeadline = System.currentTimeMillis() + debounceMs;
        }
    }
}

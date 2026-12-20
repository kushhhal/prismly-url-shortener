package prismly;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Tiny JUnit-like runner: discovers *Test classes in a directory, runs @Test methods, exits non-zero on failure. */
public final class TestRunner {
    public static void main(String[] args) throws Exception {
        System.setProperty("prismly.pbkdf2.iterations", "1000");   // fast hashing for tests only
        Path dir = Path.of(args.length > 0 ? args[0] : "build/test");
        String filter = args.length > 1 ? args[1] : "";
        List<Class<?>> classes = new ArrayList<>();
        try (Stream<Path> s = Files.walk(dir)) {
            for (Path p : s.filter(x -> x.toString().endsWith("Test.class")).sorted().collect(Collectors.toList())) {
                String rel = dir.relativize(p).toString().replace('/', '.').replace('\\', '.');
                classes.add(Class.forName(rel.substring(0, rel.length() - 6)));
            }
        }
        int pass = 0, fail = 0;
        long t0 = System.currentTimeMillis();
        List<String> failures = new ArrayList<>();
        ExecutorService ex = Executors.newCachedThreadPool(r -> { Thread t = new Thread(r, "test"); t.setDaemon(true); return t; });
        for (Class<?> c : classes) {
            if (!Modifier.isPublic(c.getModifiers()) || !c.getSimpleName().contains(filter)) continue;
            List<Method> tests = new ArrayList<>();
            for (Method m : c.getDeclaredMethods()) if (m.isAnnotationPresent(Test.class)) tests.add(m);
            if (tests.isEmpty()) continue;
            tests.sort(Comparator.comparing(Method::getName));
            System.out.println("\n" + c.getSimpleName());
            invokeStatic(c, BeforeAll.class);
            for (Method m : tests) {
                long s = System.currentTimeMillis();
                Throwable err = null;
                Future<?> f = ex.submit(() -> { m.invoke(c.getDeclaredConstructor().newInstance()); return null; });
                try { f.get(120, TimeUnit.SECONDS); }
                catch (TimeoutException e) { f.cancel(true); err = new AssertionError("timed out after 120s"); }
                catch (ExecutionException e) {
                    err = e.getCause() instanceof InvocationTargetException ite ? ite.getCause() : e.getCause();
                }
                long ms = System.currentTimeMillis() - s;
                if (err == null) { pass++; System.out.printf("  [PASS] %s (%d ms)%n", m.getName(), ms); }
                else {
                    fail++;
                    System.out.printf("  [FAIL] %s (%d ms)%n         %s%n", m.getName(), ms, err);
                    failures.add(c.getSimpleName() + "." + m.getName() + ": " + err);
                    StackTraceElement[] st = err.getStackTrace();
                    for (int i = 0; i < Math.min(4, st.length); i++) System.out.println("           at " + st[i]);
                }
            }
            invokeStatic(c, AfterAll.class);
        }
        System.out.printf("%n==== %d passed, %d failed, %d total in %.1fs ====%n", pass, fail, pass + fail, (System.currentTimeMillis() - t0) / 1000.0);
        failures.forEach(f -> System.out.println("FAILED: " + f));
        System.exit(fail == 0 && pass > 0 ? 0 : 1);
    }

    private static void invokeStatic(Class<?> c, Class<? extends java.lang.annotation.Annotation> a) throws Exception {
        for (Method m : c.getDeclaredMethods())
            if (m.isAnnotationPresent(a)) {
                try { m.invoke(null); }
                catch (InvocationTargetException e) { throw new RuntimeException("setup/teardown failed in " + c.getSimpleName(), e.getCause()); }
            }
    }
}

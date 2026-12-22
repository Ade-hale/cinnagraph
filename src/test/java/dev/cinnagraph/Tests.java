package dev.cinnagraph;

import java.nio.file.*;
import java.util.*;

/** Zero-dependency test harness: boundary matrix + fixture accuracy vs hand-written truth. */
public final class Tests {
    static int passed, failed;
    public static void main(String[] args) throws Exception {
        fixtureAccuracy();
        boundary();
        round2();
        round3();
        round4();
        round5();
        round6();
        round7();
        round8();
        round9();
        cliCoverage();
        System.out.printf("%n%d passed, %d failed%n", passed, failed);
        if (failed > 0) System.exit(1);
    }
    static void check(String name, boolean ok) {
        if (ok) { passed++; System.out.println("ok   " + name); }
        else { failed++; System.out.println("FAIL " + name); }
    }

    static void fixtureAccuracy() throws Exception {
        Graph g = new Scanner().scan(Path.of("examples/order-service"));
        Set<String> truthNodes = Set.of(
            "GET /api/orders/{id}", "POST /api/orders", "DELETE /api/orders/{id}",
            "com.acme.order.controller.OrderController", "com.acme.order.service.OrderService",
            "com.acme.order.mapper.OrderMapper", "com.acme.order.client.InventoryClient",
            "com.acme.order.messaging.OrderListener", "com.acme.order.job.ReportJob",
            "com.acme.order.config.OrderCacheConfig",
            "table:orders", "table:order_items",
            "topic:order-created", "topic:order-cancelled",
            "scheduled:ReportJob#nightlyReport");
        Set<String> truthEdges = Set.of(
            "GET /api/orders/{id}|com.acme.order.controller.OrderController|handled-by",
            "POST /api/orders|com.acme.order.controller.OrderController|handled-by",
            "DELETE /api/orders/{id}|com.acme.order.controller.OrderController|handled-by",
            "com.acme.order.controller.OrderController|com.acme.order.service.OrderService|injects",
            "com.acme.order.service.OrderService|com.acme.order.mapper.OrderMapper|injects",
            "com.acme.order.service.OrderService|com.acme.order.client.InventoryClient|injects",
            "com.acme.order.messaging.OrderListener|com.acme.order.mapper.OrderMapper|injects",
            "com.acme.order.job.ReportJob|com.acme.order.service.OrderService|injects",
            "com.acme.order.controller.OrderController|com.acme.order.service.OrderService|calls",
            "com.acme.order.service.OrderService|com.acme.order.client.InventoryClient|calls",
            "com.acme.order.service.OrderService|com.acme.order.mapper.OrderMapper|calls",
            "com.acme.order.messaging.OrderListener|com.acme.order.mapper.OrderMapper|calls",
            "com.acme.order.job.ReportJob|com.acme.order.service.OrderService|calls",
            "com.acme.order.mapper.OrderMapper|table:orders|reads",
            "com.acme.order.mapper.OrderMapper|table:order_items|reads",
            "com.acme.order.mapper.OrderMapper|table:orders|writes",
            "com.acme.order.mapper.OrderMapper|table:order_items|writes",
            "com.acme.order.service.OrderService|topic:order-created|publishes",
            "com.acme.order.service.OrderService|topic:order-cancelled|publishes",
            "topic:order-created|com.acme.order.messaging.OrderListener|consumed-by",
            "scheduled:ReportJob#nightlyReport|com.acme.order.job.ReportJob|triggers");
        Set<String> gotNodes = g.nodes.keySet();
        Set<String> gotEdges = new HashSet<>();
        g.edges.values().forEach(e -> gotEdges.add(e.from + "|" + e.to + "|" + e.kind));
        report("nodes", truthNodes, gotNodes);
        report("edges", truthEdges, gotEdges);
        check("fixture node recall 100%", gotNodes.containsAll(truthNodes));
        check("fixture edge recall 100%", gotEdges.containsAll(truthEdges));
        check("fixture no false-positive nodes", truthNodes.containsAll(gotNodes));
        check("fixture no false-positive edges", truthEdges.containsAll(gotEdges));
        Node svc = g.nodes.get("com.acme.order.service.OrderService");
        check("transactional methods captured", svc.attrs.getOrDefault("transactionalMethods", "").contains("createOrder"));
        Node cfg = g.nodes.get("com.acme.order.config.OrderCacheConfig");
        check("conditional bean captured", cfg.attrs.containsKey("conditionalOnProperty"));
        Node feign = g.nodes.get("com.acme.order.client.InventoryClient");
        check("feign service name captured", "inventory-service".equals(feign.attrs.get("service")));
        String trace = Main.trace(g, "POST /api/orders");
        check("trace reaches table orders", trace.contains("table orders"));
        check("trace reaches topic", trace.contains("order-created"));
        check("trace reaches feign", trace.contains("InventoryClient"));
        String impact = Main.impact(g, "orders");
        check("impact of orders reaches endpoints", impact.contains("POST /api/orders"));
        check("impact of orders reaches scheduled", impact.contains("nightlyReport"));
        String html = Html.render(g, "order-service");
        check("html self-contained (no CDN)", !html.contains("https://cdn") && !html.contains("src=\"http"));
        check("html contains endpoint", html.contains("/api/orders"));
        check("json contains warnings array", Json.graph(g, "x").contains("\"warnings\""));
    }
    static void report(String what, Set<String> truth, Set<String> got) {
        long hit = truth.stream().filter(got::contains).count();
        System.out.printf("fixture %s: recall %d/%d (%.0f%%), precision %d/%d (%.0f%%)%n",
            what, hit, truth.size(), 100.0 * hit / truth.size(),
            hit, got.size(), got.isEmpty() ? 100.0 : 100.0 * hit / got.size());
        truth.stream().filter(x -> !got.contains(x)).forEach(x -> System.out.println("  missed: " + x));
        got.stream().filter(x -> !truth.contains(x)).forEach(x -> System.out.println("  extra:  " + x));
    }

    static Path dirOf(Map<String, String> files) throws Exception {
        Path dir = Files.createTempDirectory("sg-test");
        for (var e : files.entrySet()) {
            Path p = dir.resolve(e.getKey());
            Files.createDirectories(p.getParent());
            Files.writeString(p, e.getValue());
        }
        return dir;
    }
    static Graph scanOf(Map<String, String> files) throws Exception {
        return new Scanner().scan(dirOf(files));
    }
    static boolean hasEdge(Graph g, String fromPart, String toPart, String kind) {
        return g.edges.values().stream().anyMatch(e ->
            e.from.contains(fromPart) && e.to.contains(toPart) && e.kind.equals(kind));
    }

    static void boundary() throws Exception {
        // empty directory
        Graph g = scanOf(Map.of());
        check("empty dir -> no nodes", g.nodes.isEmpty());

        // class without stereotype annotations is ignored
        g = scanOf(Map.of("a/Plain.java", "package a; public class Plain { void x() {} }"));
        check("no-annotation class ignored", g.nodes.isEmpty());

        // overloaded methods: call labels carry arity
        g = scanOf(Map.of(
            "a/S.java", "package a; import org.springframework.stereotype.Service; @Service public class S {"
                + " public void run() {} public void run(int x) {} }",
            "a/C.java", "package a; import org.springframework.web.bind.annotation.*; @RestController public class C {"
                + " private final S s; public C(S s){this.s=s;}"
                + " @GetMapping(\"/x\") public void x(){ s.run(); s.run(1); } }"));
        check("overload arity in call label",
            g.edges.values().stream().anyMatch(e -> e.label.contains("run/0"))
            && g.edges.values().stream().anyMatch(e -> e.label.contains("run/1")));

        // same simple name in two packages, import disambiguates
        g = scanOf(Map.of(
            "a/Helper.java", "package a; import org.springframework.stereotype.Service; @Service public class Helper {}",
            "b/Helper.java", "package b; import org.springframework.stereotype.Service; @Service public class Helper {}",
            "c/Use.java", "package c; import a.Helper; import org.springframework.stereotype.Service;"
                + " @Service public class Use { private final Helper h; public Use(Helper h){this.h=h;} }"));
        check("same-name resolved by import", hasEdge(g, "c.Use", "a.Helper", "injects")
            && !hasEdge(g, "c.Use", "b.Helper", "injects"));

        // same name, no import, different package -> ambiguous, no guessed edge
        g = scanOf(Map.of(
            "a/Helper.java", "package a; import org.springframework.stereotype.Service; @Service public class Helper {}",
            "b/Helper.java", "package b; import org.springframework.stereotype.Service; @Service public class Helper {}",
            "c/Use.java", "package c; import org.springframework.stereotype.Service;"
                + " @Service public class Use { private final Helper h; public Use(Helper h){this.h=h;} }"));
        check("ambiguous type -> warning, no edge", !hasEdge(g, "c.Use", "Helper", "injects")
            && g.warnings.stream().anyMatch(w -> w.contains("ambiguous")));

        // circular calls terminate in impact/trace
        g = scanOf(Map.of(
            "a/A.java", "package a; import org.springframework.stereotype.Service; @Service public class A {"
                + " private B b; public void go(){ b.go(); } }",
            "a/B.java", "package a; import org.springframework.stereotype.Service; @Service public class B {"
                + " private A a; public void go(){ a.go(); } }"));
        check("circular calls: impact terminates", Main.impact(g, "a.A").contains("a.B"));
        check("circular calls: trace marks seen", Main.trace(g, "a.A").contains("(seen)"));

        // mapper without XML -> no tables, no crash
        g = scanOf(Map.of("a/M.java",
            "package a; import org.apache.ibatis.annotations.Mapper; @Mapper public interface M { String q(); }"));
        check("mapper without XML -> no table nodes",
            g.nodes.values().stream().noneMatch(n -> n.kind.equals("table")));

        // malformed XML: no namespace / no statements
        g = scanOf(Map.of("M.xml", "<mapper><select id=\"q\">SELECT * FROM t</select></mapper>"));
        check("XML without namespace -> warning", g.warnings.stream().anyMatch(w -> w.contains("namespace")));
        g = scanOf(Map.of("M.xml", "<mapper namespace=\"a.M\"></mapper>"));
        check("XML without statements -> warning + mapper node",
            g.warnings.stream().anyMatch(w -> w.contains("no statements")) && g.nodes.containsKey("a.M"));

        // annotation path from own constant + concatenation
        g = scanOf(Map.of("a/C.java",
            "package a; import org.springframework.web.bind.annotation.*; @RestController"
            + " @RequestMapping(C.BASE) public class C { public static final String BASE = \"/api\";"
            + " @GetMapping(\"/items\") public void x() {} }"));
        check("constant base path resolved", g.nodes.containsKey("GET /api/items"));

        // annotation path from another class's constant
        g = scanOf(Map.of(
            "a/Paths.java", "package a; public class Paths { public static final String BASE = \"/v2\"; }",
            "a/C.java", "package a; import org.springframework.web.bind.annotation.*; @RestController"
            + " @RequestMapping(Paths.BASE + \"/things\") public class C {"
            + " @PostMapping public void x() {} }"));
        check("cross-class constant resolved", g.nodes.containsKey("POST /v2/things"));

        // unresolved constant stays visible, medium confidence, warning
        g = scanOf(Map.of("a/C.java",
            "package a; import org.springframework.web.bind.annotation.*; @RestController"
            + " @RequestMapping(External.BASE) public class C { @GetMapping(\"/y\") public void x() {} }"));
        check("unresolved constant placeholder + warning",
            g.nodes.keySet().stream().anyMatch(id -> id.contains("{External.BASE}"))
            && g.warnings.stream().anyMatch(w -> w.contains("unresolved constant")));

        // path joining with trailing/leading slashes
        g = scanOf(Map.of("a/C.java",
            "package a; import org.springframework.web.bind.annotation.*; @RestController"
            + " @RequestMapping(\"/api/\") public class C { @GetMapping(\"/z/\") public void x() {} }"));
        check("path join normalizes slashes", g.nodes.containsKey("GET /api/z"));

        // field injection with @Autowired
        g = scanOf(Map.of(
            "a/S.java", "package a; import org.springframework.stereotype.Service; @Service public class S {}",
            "a/C.java", "package a; import org.springframework.beans.factory.annotation.Autowired;"
                + " import org.springframework.stereotype.Component; @Component public class C {"
                + " @Autowired private S s; }"));
        check("@Autowired field injection", hasEdge(g, "a.C", "a.S", "injects"));

        // RabbitListener + annotation SQL
        g = scanOf(Map.of(
            "a/L.java", "package a; import org.springframework.amqp.rabbit.annotation.RabbitListener;"
                + " import org.springframework.stereotype.Component; @Component public class L {"
                + " @RabbitListener(queues = \"jobs\") public void on(String m) {} }",
            "a/M.java", "package a; import org.apache.ibatis.annotations.*; @Mapper public interface M {"
                + " @Select(\"SELECT * FROM users WHERE id = #{id}\") String q(long id);"
                + " @Delete(\"DELETE FROM users WHERE id = #{id}\") int d(long id); }"));
        check("rabbit queue consumed-by", hasEdge(g, "topic:jobs", "a.L", "consumed-by"));
        check("annotation SQL read+write", hasEdge(g, "a.M", "table:users", "reads")
            && hasEdge(g, "a.M", "table:users", "writes"));

        // RequestMapping with method= and value=
        g = scanOf(Map.of("a/C.java",
            "package a; import org.springframework.web.bind.annotation.*; @RestController public class C {"
            + " @RequestMapping(value = \"/old\", method = RequestMethod.PUT) public void x() {} }"));
        check("RequestMapping method attr", g.nodes.containsKey("PUT /old"));

        // comments containing annotations do not create phantom nodes
        g = scanOf(Map.of("a/C.java",
            "package a; /* @RestController */ public class C { // @GetMapping(\"/ghost\")\n }"));
        check("commented annotations ignored", g.nodes.isEmpty());

        // interface -> impl chain stays connected (mall-style layering)
        g = scanOf(Map.of(
            "a/Svc.java", "package a; public interface Svc { void go(); }",
            "a/SvcImpl.java", "package a; import org.springframework.stereotype.Service;"
                + " @Service public class SvcImpl implements Svc { public void go() {} }",
            "a/C.java", "package a; import org.springframework.web.bind.annotation.*; @RestController"
                + " public class C { private final Svc s; public C(Svc s){this.s=s;}"
                + " @GetMapping(\"/go\") public void go(){ s.go(); } }"));
        check("interface node + implemented-by edge",
            g.nodes.containsKey("a.Svc") && hasEdge(g, "a.Svc", "a.SvcImpl", "implemented-by")
            && Main.trace(g, "GET /go").contains("SvcImpl"));

        // multiple implementations -> warning, all shown
        g = scanOf(Map.of(
            "a/Svc.java", "package a; public interface Svc {}",
            "a/One.java", "package a; import org.springframework.stereotype.Service; @Service public class One implements Svc {}",
            "a/Two.java", "package a; import org.springframework.stereotype.Service; @Service public class Two implements Svc {}"));
        check("multi-impl warning", g.warnings.stream().anyMatch(w -> w.contains("multiple implementations"))
            && hasEdge(g, "a.Svc", "a.One", "implemented-by") && hasEdge(g, "a.Svc", "a.Two", "implemented-by"));

        // mapper interface without @Mapper, known only from XML namespace
        g = scanOf(Map.of(
            "a/M.java", "package a; public interface M { int insert(Object o); }",
            "a/S.java", "package a; import org.springframework.stereotype.Service; @Service public class S {"
                + " private final M m; public S(M m){this.m=m;} }",
            "M.xml", "<mapper namespace=\"a.M\"><insert id=\"insert\">"
                + "<selectKey>SELECT LAST_INSERT_ID()</selectKey>INSERT INTO t VALUES (1)</insert></mapper>"));
        check("XML-only mapper node + inject + insert is write",
            g.nodes.get("a.M") != null && g.nodes.get("a.M").kind.equals("mapper")
            && hasEdge(g, "a.S", "a.M", "injects") && hasEdge(g, "a.M", "table:t", "writes"));

        // Spring Data repository + JPA entity table
        g = scanOf(Map.of(
            "a/User.java", "package a; import jakarta.persistence.*; @Entity @Table(name=\"users\") public class User {}",
            "a/UserRepo.java", "package a; import org.springframework.data.jpa.repository.JpaRepository;"
                + " public interface UserRepo extends JpaRepository<User, Long> {}",
            "a/C.java", "package a; import org.springframework.web.bind.annotation.*; @RestController"
                + " public class C { private final UserRepo r; public C(UserRepo r){this.r=r;} }"));
        check("JpaRepository + entity maps-to table",
            g.nodes.get("a.UserRepo").kind.equals("repository")
            && hasEdge(g, "a.C", "a.UserRepo", "injects") && hasEdge(g, "a.User", "table:users", "maps-to"));

        // MyBatis-Plus BaseMapper + @TableName
        g = scanOf(Map.of(
            "a/Order.java", "package a; import com.baomidou.mybatisplus.annotation.TableName;"
                + " @TableName(\"orders\") public class Order {}",
            "a/OrderMapper.java", "package a; import com.baomidou.mybatisplus.core.mapper.BaseMapper;"
                + " public interface OrderMapper extends BaseMapper<Order> {}"));
        check("BaseMapper + TableName", g.nodes.get("a.OrderMapper").kind.equals("mapper")
            && hasEdge(g, "a.OrderMapper", "a.Order", "maps-to")
            && hasEdge(g, "a.Order", "table:orders", "maps-to"));

        // @Bean defines + @AutoConfiguration recognized
        g = scanOf(Map.of("a/Cfg.java",
            "package a; import org.springframework.boot.autoconfigure.AutoConfiguration;"
            + " import org.springframework.context.annotation.Bean; @AutoConfiguration public class Cfg {"
            + " @Bean public Widget widget() { return new Widget(); } }",
            "a/Widget.java", "package a; public class Widget {}"));
        check("@Bean defines edge", hasEdge(g, "a.Cfg", "a.Widget", "defines")
            && g.nodes.get("a.Cfg").kind.equals("config"));

        // placeholder resolved from application.yml, default used, unknown warned
        g = scanOf(Map.of(
            "src/main/resources/application.yml", "app:\n  topic: orders-in\nspring:\n  profiles:\n    active: dev\n",
            "a/L.java", "package a; import org.springframework.kafka.annotation.KafkaListener;"
                + " import org.springframework.stereotype.Component; @Component public class L {"
                + " @KafkaListener(topics = \"${app.topic}\") public void a(String m) {}"
                + " @KafkaListener(topics = \"${missing.topic:fallback-topic}\") public void b(String m) {}"
                + " @KafkaListener(topics = \"${no.such.key}\") public void c(String m) {} }"));
        check("placeholder from yml + default + unknown warning",
            g.nodes.containsKey("topic:orders-in") && g.nodes.containsKey("topic:fallback-topic")
            && g.warnings.stream().anyMatch(w -> w.contains("unresolved placeholder")));

        // test sources and build output excluded
        g = scanOf(Map.of(
            "src/test/java/a/FakeController.java", "package a; import org.springframework.web.bind.annotation.*;"
                + " @RestController public class FakeController { @GetMapping(\"/fake\") public void x() {} }",
            "target/generated/a/Gen.java", "package a; import org.springframework.stereotype.Service;"
                + " @Service public class Gen {}"));
        check("src/test and target excluded", g.nodes.isEmpty());

        // impact/trace on unknown symbol
        check("impact unknown symbol", Main.impact(g, "nope").contains("no node matches"));
        check("trace unknown symbol", Main.trace(g, "nope").contains("no node matches"));
    }

    static void round2() throws Exception {
        // --- method-scoped trace: sibling methods not expanded ---
        Graph g = new Scanner().scan(Path.of("examples/order-service"));
        String post = Main.trace(g, "POST /api/orders");
        check("method trace POST writes only", post.contains("writes: insertOrder")
            && !post.contains("order-cancelled") && !post.contains("reads:"));
        String get = Main.trace(g, "GET /api/orders/{id}");
        check("method trace GET reads only", get.contains("reads: selectOrder")
            && !get.contains("writes:") && !get.contains("publishes"));
        // --- Class#method impact ---
        String imp = Main.impact(g, "OrderService#createOrder");
        check("impact #createOrder only POST", imp.contains("POST /api/orders")
            && !imp.contains("GET /api/orders") && !imp.contains("nightlyReport"));
        imp = Main.impact(g, "OrderService#findOrder");
        check("impact #findOrder GET+scheduled", imp.contains("GET /api/orders/{id}")
            && imp.contains("nightlyReport") && !imp.contains("POST /api/orders"));
        check("impact unknown method", Main.impact(g, "OrderService#nope").contains("no node matches"));
        check("impact class-level unchanged", Main.impact(g, "OrderService").contains("POST /api/orders")
            && Main.impact(g, "OrderService").contains("nightlyReport"));
        // --- MCP helpers ---
        check("list_endpoints", Main.listEndpoints(g).contains("3 endpoints")
            && Main.listEndpoints(g).contains("OrderController#createOrder"));
        String writers = Main.tableAccess(g, "orders", true);
        check("table writers method-scoped", writers.contains("POST /api/orders")
            && !writers.contains("GET /api/orders"));
        String readers = Main.tableAccess(g, "orders", false);
        check("table readers method-scoped", readers.contains("GET /api/orders/{id}")
            && !readers.contains("POST /api/orders"));
        check("tableAccess unknown table", Main.tableAccess(g, "nope", true).contains("no table matches"));
        check("graph_stats", Main.graphStats(g).contains("nodes: 15") && Main.graphStats(g).contains("endpoint=3"));
        check("json method fields + stats", Json.graph(g, "x").contains("\"fromMethod\"")
            && Json.graph(g, "x").contains("\"toMethod\"") && Json.graph(g, "x").contains("\"scanMillis\""));
        String html = Html.render(g, "order-service");
        check("html kind toggles + sidebar + png export", html.contains("kindToggle")
            && html.contains("id=\"sidebar\"") && html.contains("exportPng") && html.contains("const DATA="));

        // --- self-call delegation in trace + impact ---
        g = scanOf(Map.of(
            "a/S.java", "package a; import org.springframework.stereotype.Service; @Service public class S {"
                + " private final M m; public S(M m){this.m=m;}"
                + " public void entry(){ helper(); } private void helper(){ m.insert(); }"
                + " public void other(){ m.delete(); } }",
            "a/M.java", "package a; import org.apache.ibatis.annotations.*; @Mapper public interface M {"
                + " @Insert(\"INSERT INTO t VALUES (1)\") int insert();"
                + " @Delete(\"DELETE FROM t WHERE id=1\") int delete(); }",
            "a/C.java", "package a; import org.springframework.web.bind.annotation.*; @RestController"
                + " public class C { private final S s; public C(S s){this.s=s;}"
                + " @PostMapping(\"/go\") public void go(){ s.entry(); } }"));
        String tr = Main.trace(g, "POST /go");
        check("trace follows self-call, not sibling", tr.contains("self-call: entry -> helper")
            && tr.contains("writes: insert") && !tr.contains("delete"));
        check("impact #helper reaches endpoint via self-call",
            Main.impact(g, "S#helper").contains("POST /go"));
        check("impact #other does not reach endpoint",
            !Main.impact(g, "S#other").contains("POST /go"));

        // --- Dubbo ---
        g = scanOf(Map.of(
            "a/UserApi.java", "package a; public interface UserApi { String get(long id); }",
            "a/UserApiImpl.java", "package a; import org.apache.dubbo.config.annotation.DubboService;"
                + " @DubboService(interfaceClass = UserApi.class) public class UserApiImpl implements UserApi {"
                + " public String get(long id){ return \"x\"; } }",
            "a/Consumer.java", "package a; import org.apache.dubbo.config.annotation.DubboReference;"
                + " import org.springframework.stereotype.Service; @Service public class Consumer {"
                + " @DubboReference private UserApi userApi; @DubboReference private OrderApi orderApi;"
                + " public String go(){ return userApi.get(1); } }"));
        check("dubbo service attrs", "dubbo".equals(g.nodes.get("a.UserApiImpl").attrs.get("protocol")));
        check("dubbo-ref in-repo interface + external node",
            hasEdge(g, "a.Consumer", "a.UserApi", "dubbo-ref")
            && g.nodes.containsKey("dubbo:OrderApi") && hasEdge(g, "a.Consumer", "dubbo:OrderApi", "dubbo-ref"));
        check("dubbo call edge", hasEdge(g, "a.Consumer", "a.UserApi", "calls"));
        g = scanOf(Map.of("a/Legacy.java",
            "package a; import org.apache.dubbo.config.annotation.Service;"
            + " @Service public class Legacy { public void go(){} }"));
        check("legacy dubbo @Service", g.nodes.containsKey("a.Legacy")
            && "dubbo".equals(g.nodes.get("a.Legacy").attrs.get("protocol")));

        // --- cache / async / events ---
        g = scanOf(Map.of("a/S.java",
            "package a; import org.springframework.stereotype.Service;"
            + " import org.springframework.cache.annotation.*; import org.springframework.scheduling.annotation.Async;"
            + " import org.springframework.context.event.EventListener;"
            + " import org.springframework.context.ApplicationEventPublisher;"
            + " @Service public class S { private ApplicationEventPublisher publisher;"
            + " @Cacheable(\"users\") public String get(long id){ return \"x\"; }"
            + " @CacheEvict(cacheNames = {\"users\", \"roles\"}) public void evict(){}"
            + " @Async public void later(){}"
            + " @EventListener public void on(UserCreated e){}"
            + " public void fire(){ publisher.publishEvent(new UserCreated()); } }",
            "a/UserCreated.java", "package a; public class UserCreated {}"));
        Node svc = g.nodes.get("a.S");
        check("cacheable attr + edge", svc.attrs.getOrDefault("cachedMethods", "").contains("get(users)")
            && hasEdge(g, "a.S", "cache:users", "caches"));
        check("cache evict multi names", hasEdge(g, "a.S", "cache:roles", "evicts"));
        check("async attr + edge", svc.attrs.getOrDefault("asyncMethods", "").contains("later")
            && hasEdge(g, "a.S", "a.S", "async"));
        check("event listener + publish", hasEdge(g, "event:UserCreated", "a.S", "consumed-by")
            && hasEdge(g, "a.S", "event:UserCreated", "publishes"));

        // --- StreamListener + functional bindings ---
        g = scanOf(Map.of("a/Flow.java",
            "package a; import org.springframework.cloud.stream.annotation.StreamListener;"
            + " import org.springframework.context.annotation.*; import java.util.function.*;"
            + " @Configuration public class Flow {"
            + " @StreamListener(\"orders-in\") public void on(String m){}"
            + " @Bean public Consumer<String> audit(){ return m -> {}; }"
            + " @Bean public Supplier<String> ticks(){ return () -> \"t\"; } }"));
        check("stream listener", hasEdge(g, "topic:orders-in", "a.Flow", "consumed-by"));
        check("functional consumer/supplier bindings",
            hasEdge(g, "topic:audit", "a.Flow", "consumed-by")
            && hasEdge(g, "a.Flow", "topic:ticks", "publishes"));

        // --- WebFlux functional routes ---
        g = scanOf(Map.of("a/Routes.java",
            "package a; import org.springframework.stereotype.Component;"
            + " import org.springframework.web.reactive.function.server.*;"
            + " import static org.springframework.web.reactive.function.server.RequestPredicates.*;"
            + " @Component public class Routes {"
            + " public RouterFunction<ServerResponse> endpoint() {"
            + "   return RouterFunctions.route(GET(\"/legacy\"), this::legacy)"
            + "     .andRoute(POST(\"/legacy\"), this::create); }"
            + " public RouterFunction<ServerResponse> builder() {"
            + "   return SpringdocRouteBuilder.route().GET(\"posts\", this::list)"
            + "     .POST(\"posts\", this::createPost).build(); }"
            + " Object legacy(Object r){ return null; } Object create(Object r){ return null; }"
            + " Object list(Object r){ return null; } Object createPost(Object r){ return null; } }"));
        check("router predicate routes", g.nodes.containsKey("GET /legacy") && g.nodes.containsKey("POST /legacy"));
        check("router builder routes + handler", g.nodes.containsKey("GET /posts")
            && "Routes#list".equals(g.nodes.get("GET /posts").attrs.get("handler"))
            && "medium".equals(g.nodes.get("GET /posts").confidence));
        check("router warning about group prefix",
            g.warnings.stream().anyMatch(w -> w.contains("functional WebFlux")));
        g = scanOf(Map.of("a/Nested.java",
            "package a; import org.springframework.stereotype.Component;"
            + " import org.springframework.web.reactive.function.server.*;"
            + " @Component public class Nested { private Handler handler;"
            + " public RouterFunction<ServerResponse> endpoint() {"
            + "   return RouterFunctions.nest(RequestPredicates.path(\"/users\"),"
            + "     SpringdocRouteBuilder.route().POST(\"/{name}/disable\", handler::disable).build()); } }"));
        check("router nest prefix + external handler ref", g.nodes.containsKey("POST /users/{name}/disable")
            && "handler::disable".equals(g.nodes.get("POST /users/{name}/disable").attrs.get("handler")));

        // --- MyBatis <sql> fragments + include (nested + cycle) ---
        g = scanOf(Map.of(
            "a/M.java", "package a; import org.apache.ibatis.annotations.Mapper;"
            + " @Mapper public interface M { String q(); }",
            "M.xml", "<mapper namespace=\"a.M\">"
            + "<sql id=\"cols\">id, name</sql>"
            + "<sql id=\"base\">SELECT <include refid=\"cols\"/> FROM users</sql>"
            + "<sql id=\"loop\">x <include refid=\"loop\"/></sql>"
            + "<select id=\"q\"><include refid=\"base\"/> WHERE id=1</select>"
            + "<select id=\"meta\">SELECT * FROM information_schema.tables</select>"
            + "</mapper>"));
        check("sql fragment include expanded", hasEdge(g, "a.M", "table:users", "reads"));
        check("information_schema qualified", g.nodes.containsKey("table:information_schema.tables"));

        // --- --exclude ---
        Path dir = Files.createTempDirectory("cg-exclude");
        for (String rel : List.of("src/main/java/a/Keep.java", "generated/a/Skip.java", "mod-b/a/Skip2.java")) {
            Path pth = dir.resolve(rel);
            Files.createDirectories(pth.getParent());
            Files.writeString(pth, "package a; import org.springframework.stereotype.Service;"
                + " @Service public class " + pth.getFileName().toString().replace(".java", "") + " {}");
        }
        Graph all = new Scanner().scan(dir);
        Graph filtered = new Scanner().scan(dir, Set.of("generated", "mod-b"));
        check("exclude segment + prefix", all.nodes.size() == 3 && filtered.nodes.size() == 1
            && filtered.nodes.containsKey("a.Keep"));
        check("exclude empty entry ignored", !Scanner.excluded("a/B.java", Set.of("")));
        check("scan stats recorded", filtered.filesScanned == 1 && filtered.scanMillis >= 0);
    }

    static Map<String, String> shopFiles() {
        return Map.of(
            "src/main/java/a/C.java", String.join("\n",
                "package a;",
                "import org.springframework.web.bind.annotation.*;",
                "@RestController",
                "public class C {",
                "    private final S s;",
                "    public C(S s) { this.s = s; }",
                "    @PostMapping(\"/orders\")",
                "    public String create() { return s.create(); }",
                "    @GetMapping(\"/orders\")",
                "    public String find() { return s.find(); }",
                "}"),
            "src/main/java/a/S.java", String.join("\n",
                "package a;",
                "import org.springframework.stereotype.Service;",
                "@Service",
                "public class S {",
                "    private final M m;",
                "    public S(M m) { this.m = m; }",
                "    public String create() {",
                "        m.insert();",
                "        return \"ok\";",
                "    }",
                "    public String find() {",
                "        return m.select();",
                "    }",
                "}"),
            "src/main/java/a/M.java", String.join("\n",
                "package a;",
                "import org.apache.ibatis.annotations.Mapper;",
                "@Mapper",
                "public interface M {",
                "    int insert();",
                "    String select();",
                "}"),
            "src/main/resources/mapper/M.xml", String.join("\n",
                "<mapper namespace=\"a.M\">",
                "  <insert id=\"insert\">INSERT INTO orders VALUES (1)</insert>",
                "  <select id=\"select\">SELECT * FROM orders</select>",
                "</mapper>"));
    }
    static String patch(String path, int newLine, String context) {
        return "diff --git a/" + path + " b/" + path + "\n"
            + "--- a/" + path + "\n+++ b/" + path + "\n"
            + "@@ -" + (newLine - 1) + ",0 +" + newLine + " @@ " + context + "\n"
            + "+        // changed\n";
    }

    static void round3() throws Exception {
        // ---------- overload distinction ----------
        Graph g = scanOf(Map.of(
            "a/S.java", "package a; import org.springframework.stereotype.Service; import java.util.Map;"
                + " @Service public class S { public void run() {} public void run(int x) {}"
                + " public void m(Map<String, Integer> a, String b) {} }",
            "a/C.java", "package a; import org.springframework.web.bind.annotation.*; import java.util.Map;"
                + " @RestController public class C { private final S s; public C(S s){this.s=s;}"
                + " @GetMapping(\"/a\") public void a(){ s.run(); }"
                + " @GetMapping(\"/b\") public void b(){ s.run(1); s.m(Map.of(), \"y\"); } }"));
        check("impact #run/0 only /a", Main.impact(g, "S#run/0").contains("GET /a")
            && !Main.impact(g, "S#run/0").contains("GET /b"));
        check("impact #run/1 only /b", Main.impact(g, "S#run/1").contains("GET /b")
            && !Main.impact(g, "S#run/1").contains("GET /a"));
        check("impact #run both overloads", Main.impact(g, "S#run").contains("GET /a")
            && Main.impact(g, "S#run").contains("GET /b"));
        check("impact #run/5 unknown arity", Main.impact(g, "S#run/5").contains("no node matches"));
        check("generics param arity m/2", g.declaredMethods.get("a.S").contains("m/2")
            && g.edges.values().stream().anyMatch(e -> "m/2".equals(e.toMethod)));
        // self-call overload resolution
        g = scanOf(Map.of(
            "a/S.java", "package a; import org.springframework.stereotype.Service; @Service public class S {"
                + " public void entry(){ helper(1); }"
                + " private void helper() {} private void helper(int x) {} }",
            "a/C.java", "package a; import org.springframework.web.bind.annotation.*; @RestController"
                + " public class C { private final S s; public C(S s){this.s=s;}"
                + " @PostMapping(\"/go\") public void go(){ s.entry(); } }"));
        check("self-call overload #helper/1 reaches endpoint",
            Main.impact(g, "S#helper/1").contains("POST /go"));
        check("self-call overload #helper/0 does not",
            !Main.impact(g, "S#helper/0").contains("POST /go"));

        // ---------- diff-impact ----------
        var parsed = DiffImpact.parsePatch(
            "diff --git a/old.java b/new.java\nrename from old.java\nrename to new.java\n"
            + "--- a/old.java\n+++ b/new.java\n@@ -1,0 +2,2 @@ class X {\n+line\n+line2\n"
            + "diff --git a/gone.java b/gone.java\ndeleted file mode 100644\n"
            + "--- a/gone.java\n+++ /dev/null\n@@ -1 +0,0 @@\n-old\n"
            + "diff --git a/fresh.java b/fresh.java\nnew file mode 100644\n"
            + "--- /dev/null\n+++ b/fresh.java\n@@ -0,0 +1 @@\n+new\n");
        check("patch parse rename/delete/add", parsed.size() == 3
            && parsed.get(0).path().equals("new.java") && parsed.get(0).newLines().equals(List.of(2, 3))
            && parsed.get(1).deleted() && parsed.get(2).added());

        Path shop = dirOf(shopFiles());
        Graph sg = new Scanner().scan(shop);
        var r = DiffImpact.analyze(sg, shop, DiffImpact.parsePatch(
            patch("src/main/java/a/S.java", 8, "public class S {")));
        check("diff service write method mapped", r.items.get(0).methods.equals(List.of("create/0"))
            && r.endpoints.contains("POST /orders") && !r.endpoints.contains("GET /orders"));
        check("diff write path tables + high risk", r.tables.contains("orders") && r.risk.equals("high"));
        check("diff markdown PR format", DiffImpact.renderMarkdown(r).contains("## Cinnagraph diff impact")
            && DiffImpact.renderMarkdown(r).contains("| `src/main/java/a/S.java` |"));
        check("diff json format", DiffImpact.renderJson(r).contains("\"risk\": \"high\"")
            && DiffImpact.renderJson(r).contains("\"POST /orders\""));
        r = DiffImpact.analyze(sg, shop, DiffImpact.parsePatch(
            patch("src/main/java/a/S.java", 12, "public class S {")));
        check("diff read-only method medium risk", r.items.get(0).methods.equals(List.of("find/0"))
            && r.risk.equals("medium") && r.endpoints.contains("GET /orders"));
        r = DiffImpact.analyze(sg, shop, DiffImpact.parsePatch(
            patch("src/main/java/a/S.java", 2, "")));
        check("diff class-level fallback", r.items.get(0).classLevel
            && r.endpoints.contains("POST /orders") && r.endpoints.contains("GET /orders"));
        r = DiffImpact.analyze(sg, shop, DiffImpact.parsePatch(
            patch("src/main/resources/mapper/M.xml", 2, "")));
        check("diff mapper XML statement mapped", r.items.get(0).kind.equals("mapper")
            && r.items.get(0).methods.equals(List.of("insert/0")) && r.risk.equals("high")
            && r.endpoints.contains("POST /orders"));
        r = DiffImpact.analyze(sg, shop, DiffImpact.parsePatch(
            patch("src/main/java/a/C.java", 8, "public class C {")));
        check("diff controller handler high risk", r.risk.equals("high")
            && r.reasons.stream().anyMatch(x -> x.contains("API contract")));
        r = DiffImpact.analyze(sg, shop, DiffImpact.parsePatch(
            "diff --git a/src/main/java/a/S.java b/src/main/java/a/S.java\n"
            + "--- a/src/main/java/a/S.java\n+++ b/src/main/java/a/S.java\n"
            + "@@ -8,1 +7,0 @@ public String create() {\n-        m.insert();\n"));
        check("diff pure deletion context fallback", r.items.get(0).methods.equals(List.of("create/0")));
        r = DiffImpact.analyze(sg, shop, DiffImpact.parsePatch(
            patch("src/main/resources/application.yml", 1, "")
            + patch("README.md", 1, "")
            + patch("src/test/java/a/STest.java", 1, "")));
        check("diff config high + unmapped listed", r.risk.equals("high")
            && r.unmapped.contains("README.md") && r.unmapped.contains("src/test/java/a/STest.java"));
        r = DiffImpact.analyze(sg, shop, DiffImpact.parsePatch(
            "diff --git a/src/main/java/a/Gone.java b/src/main/java/a/Gone.java\n"
            + "deleted file mode 100644\n--- a/src/main/java/a/Gone.java\n+++ /dev/null\n"
            + "@@ -1 +0,0 @@\n-old\n"));
        check("diff deleted java high + unmapped", r.risk.equals("high")
            && r.unmapped.contains("src/main/java/a/Gone.java"));
        r = DiffImpact.analyze(sg, shop, DiffImpact.parsePatch(""));
        check("diff empty patch low", r.risk.equals("low") && r.items.isEmpty());
        check("diff text format", DiffImpact.renderText(
            DiffImpact.analyze(sg, shop, DiffImpact.parsePatch(
                patch("src/main/java/a/S.java", 8, ""))))
            .contains("risk: HIGH"));

        // ---------- check ----------
        Path bad = dirOf(Map.of(
            "a/C.java", "package a; import org.springframework.web.bind.annotation.*; @RestController"
                + " public class C { private final M m; public C(M m){this.m=m;}"
                + " @GetMapping(\"/x\") public String x(){ return m.q(); } }",
            "a/M.java", "package a; import org.apache.ibatis.annotations.Mapper;"
                + " @Mapper public interface M { String q(); }"));
        var cr = Check.run(new Scanner().scan(bad), bad, Map.of());
        check("check controller-direct-mapper violation + exit 1",
            cr.violations.stream().anyMatch(v -> v.rule().equals("controller-direct-mapper"))
            && cr.exitCode() == 1);
        cr = Check.run(sg, shop, Map.of());
        check("check compliant shop clean", cr.violations.isEmpty() && cr.exitCode() == 0
            && cr.notes.stream().anyMatch(n -> n.contains("cross-module: skipped")));
        cr = Check.run(new Scanner().scan(bad), bad,
            Map.of("controller-direct-mapper", "warn"));
        check("check warn severity exit 0", cr.exitCode() == 0 && cr.warnings() == 1);
        cr = Check.run(new Scanner().scan(bad), bad,
            Map.of("controller-direct-mapper", "off"));
        check("check off severity", cr.violations.isEmpty()
            && cr.notes.stream().anyMatch(n -> n.contains("controller-direct-mapper: off")));
        check("check json render", Check.renderJson(cr).contains("\"errors\": 0"));

        Path cyc = dirOf(Map.of(
            "a/A.java", "package a; import org.springframework.stereotype.Service; @Service public class A {"
                + " private B b; public void go(){ b.go(); } }",
            "a/B.java", "package a; import org.springframework.stereotype.Service; @Service public class B {"
                + " private A a; public void go(){ a.go(); } }"));
        cr = Check.run(new Scanner().scan(cyc), cyc, Map.of());
        check("check dependency cycle SCC", cr.violations.stream()
            .anyMatch(v -> v.rule().equals("dependency-cycle") && v.message().contains("A -> B")));
        Path ifaceCyc = dirOf(Map.of(
            "a/A.java", "package a; public interface A {}",
            "a/B.java", "package a; public interface B {}",
            "a/AImpl.java", "package a; import org.springframework.stereotype.Service;"
                + " @Service public class AImpl implements A { private B b; }",
            "a/BImpl.java", "package a; import org.springframework.stereotype.Service;"
                + " @Service public class BImpl implements B { private A a; }"));
        cr = Check.run(new Scanner().scan(ifaceCyc), ifaceCyc, Map.of());
        check("check cycle through interfaces", cr.violations.stream()
            .anyMatch(v -> v.rule().equals("dependency-cycle")));

        // cross-module: violation vs declared dependency
        Map<String, String> mods = new HashMap<>(Map.of(
            "pom.xml", "<project><artifactId>parent</artifactId><packaging>pom</packaging>"
                + "<modules><module>mod-a</module><module>mod-b</module></modules></project>",
            "mod-a/pom.xml", "<project><parent><artifactId>parent</artifactId></parent>"
                + "<artifactId>mod-a</artifactId></project>",
            "mod-b/pom.xml", "<project><parent><artifactId>parent</artifactId></parent>"
                + "<artifactId>mod-b</artifactId></project>",
            "mod-a/src/main/java/a/C.java", "package a; import org.springframework.web.bind.annotation.*;"
                + " import b.S; @RestController public class C { private final S s;"
                + " public C(S s){this.s=s;} @GetMapping(\"/x\") public String x(){ return s.go(); } }",
            "mod-b/src/main/java/b/S.java", "package b; import org.springframework.stereotype.Service;"
                + " @Service public class S { public String go(){ return \"x\"; } }"));
        Path modDir = dirOf(mods);
        cr = Check.run(new Scanner().scan(modDir), modDir, Map.of());
        check("check cross-module undeclared dependency", cr.violations.stream()
            .anyMatch(v -> v.rule().equals("cross-module")
                && v.message().contains("mod-a -> mod-b")));
        mods.put("mod-a/pom.xml", "<project><parent><artifactId>parent</artifactId></parent>"
            + "<artifactId>mod-a</artifactId><dependencies><dependency>"
            + "<artifactId>mod-b</artifactId></dependency></dependencies></project>");
        Path modDir2 = dirOf(mods);
        cr = Check.run(new Scanner().scan(modDir2), modDir2, Map.of());
        check("check cross-module declared dependency ok", cr.violations.stream()
            .noneMatch(v -> v.rule().equals("cross-module")));
        // transitive module dependency is allowed (Maven/Gradle resolve it)
        Map<String, String> trans = new HashMap<>(mods);
        trans.put("pom.xml", "<project><artifactId>parent</artifactId><packaging>pom</packaging>"
            + "<modules><module>mod-a</module><module>mod-mid</module><module>mod-b</module>"
            + "</modules></project>");
        trans.put("mod-a/pom.xml", "<project><parent><artifactId>parent</artifactId></parent>"
            + "<artifactId>mod-a</artifactId><dependencies><dependency>"
            + "<artifactId>mod-mid</artifactId></dependency></dependencies></project>");
        trans.put("mod-mid/pom.xml", "<project><parent><artifactId>parent</artifactId></parent>"
            + "<artifactId>mod-mid</artifactId><dependencies><dependency>"
            + "<artifactId>mod-b</artifactId></dependency></dependencies></project>");
        Path transDir = dirOf(trans);
        cr = Check.run(new Scanner().scan(transDir), transDir, Map.of());
        check("check cross-module transitive dependency ok", cr.violations.stream()
            .noneMatch(v -> v.rule().equals("cross-module")));
        // gradle modules
        Path gradle = dirOf(Map.of(
            "settings.gradle", "include 'mod-a', 'mod-b'\n",
            "mod-a/build.gradle", "dependencies { implementation project(':mod-b') }\n",
            "mod-b/build.gradle", "",
            "mod-a/src/main/java/a/C.java", mods.get("mod-a/src/main/java/a/C.java"),
            "mod-b/src/main/java/b/S.java", mods.get("mod-b/src/main/java/b/S.java")));
        cr = Check.run(new Scanner().scan(gradle), gradle, Map.of());
        check("check cross-module gradle declared ok", cr.violations.stream()
            .noneMatch(v -> v.rule().equals("cross-module")));
        // shop-multimodule example passes with its poms
        Path shopEx = Path.of("examples/shop-multimodule");
        cr = Check.run(new Scanner().scan(shopEx), shopEx, Map.of());
        check("check shop-multimodule example clean", cr.violations.isEmpty());
        // config file
        Path cfg = Files.createTempFile("cg-check", ".properties");
        Files.writeString(cfg, "# comment\ncontroller-direct-mapper=warn\ndependency-cycle=off\n");
        check("check config file load", Check.loadConfig(cfg)
            .equals(Map.of("controller-direct-mapper", "warn", "dependency-cycle", "off")));

        // ---------- mermaid ----------
        Graph og = new Scanner().scan(Path.of("examples/order-service"));
        String mmd = Mermaid.render(og, null, 2, 80);
        check("mermaid flowchart + subgraphs + edges", mmd.startsWith("flowchart LR")
            && mmd.contains("subgraph endpoint") && mmd.contains("-->|handled-by|")
            && mmd.contains("[\"POST /api/orders\"]"));
        String agg = Mermaid.render(og, null, 2, 5);
        check("mermaid aggregated by kind over budget",
            agg.contains("aggregated by kind") && agg.contains("endpoint (3)"));
        String focus = Mermaid.render(og, "OrderController", 1, 80);
        check("mermaid focus depth 1 neighbourhood", focus.contains("OrderService")
            && !focus.contains("[\"orders\"]") && focus.contains("neighbourhood of"));
        check("mermaid focus unknown", Mermaid.render(og, "nope", 2, 80)
            .contains("no node matches"));
        Graph manual = new Graph();
        manual.node("x", "service", "a\"b");
        check("mermaid label quote escaped", Mermaid.render(manual, null, 2, 80)
            .contains("a#quot;b"));
    }
    static boolean jsonBalanced(String json) {
        int depth = 0; boolean inStr = false;
        for (int i = 0; i < json.length(); i++) {
            char c = json.charAt(i);
            if (inStr) { if (c == '\\') i++; else if (c == '"') inStr = false; }
            else if (c == '"') inStr = true;
            else if (c == '{' || c == '[') depth++;
            else if (c == '}' || c == ']') { if (--depth < 0) return false; }
        }
        return depth == 0 && !inStr;
    }

    static void round4() throws Exception {
        // ---------- adversarial / fuzz hardening ----------
        Path bin = Files.createTempDirectory("cg-fuzz");
        Files.createDirectories(bin.resolve("a"));
        byte[] junk = new byte[4096];
        for (int i = 0; i < junk.length; i++) junk[i] = (byte) (i * 37 % 256);
        Files.write(bin.resolve("a/A.java"), junk);
        Files.write(bin.resolve("a/M.xml"), junk);
        Files.write(bin.resolve("application.yml"), junk);
        Graph g = new Scanner().scan(bin);
        check("fuzz binary files -> warnings, no crash", g.nodes.isEmpty()
            && g.warnings.size() >= 3);
        g = scanOf(Map.of("a/A.java",
            "package a; @RestController class A { @GetMapping(\"/x\") void m( { String s=\"unterminated",
            "a/M.xml", "<mapper namespace=\"a.M\"><select id=\"q\">select * from t",
            "application.yml", "a:\n  b: [unclosed\n\t- x"));
        check("fuzz truncated java/xml/yaml -> no crash", g != null);
        g = scanOf(Map.of("a/A.java", "package a; @Service class A { void m() {"
            + "if(true){".repeat(20000) + "}".repeat(20000) + "}}"));
        check("fuzz deep brace nesting", g.nodes.containsKey("a.A"));
        g = scanOf(Map.of("a/A.java", "package a; @Service class A { String s=\""
            + "x".repeat(2_000_000) + "\"; void m(){} }"));
        check("fuzz huge string literal capped", g.nodes.containsKey("a.A"));
        StringBuilder frags = new StringBuilder();
        for (int i = 0; i < 200; i++)
            frags.append("<sql id=\"f").append(i).append("\"><include refid=\"f").append(i + 1)
                 .append("\"/></sql>");
        g = scanOf(Map.of("a/M.xml", "<mapper namespace=\"a.M\">" + frags
            + "<sql id=\"f200\">from t</sql><select id=\"q\">select * <include refid=\"f0\"/></select></mapper>"));
        check("fuzz deep include chain truncated with warning",
            g.warnings.stream().anyMatch(w -> w.contains("nested too deep")));
        g = scanOf(Map.of("a/M.xml", "<mapper namespace=\"a.M\">"
            + "<sql id=\"cols\">id, name</sql>"
            + "<select id=\"a\">select <include refid=\"cols\"/> from ta</select>"
            + "<select id=\"b\">select <include refid=\"cols\"/> from tb</select></mapper>"));
        check("include sibling reuse expands twice",
            hasEdge(g, "a.M", "table:ta", "reads") && hasEdge(g, "a.M", "table:tb", "reads"));
        g = scanOf(Map.of("a/M.xml", "<mapper namespace=\"a.M\">"
            + "<select id=\"q\">select * from t ".repeat(5000) + "</mapper>"));
        check("fuzz unclosed xml statements linear", g.warnings.stream()
            .anyMatch(w -> w.contains("no statements")));
        StringBuilder deepYaml = new StringBuilder();
        for (int i = 0; i < 500; i++) deepYaml.append("  ".repeat(i)).append("k").append(i).append(":\n");
        g = scanOf(Map.of("application.yml", deepYaml.toString(),
            "a/A.java", "package a; @Service class A {}"));
        check("fuzz deep yaml nesting capped", g.nodes.containsKey("a.A")
            && g.warnings.stream().anyMatch(w -> w.contains("nested too deep")));
        Path link = Files.createTempDirectory("cg-link");
        Files.createDirectories(link.resolve("a"));
        Files.writeString(link.resolve("a/A.java"), "package a; @Service class A {}");
        Files.createSymbolicLink(link.resolve("a/loop"), link);
        Files.createSymbolicLink(link.resolve("a/B.java"), link.resolve("a/A.java"));
        g = new Scanner().scan(link);
        check("fuzz symlink loop + alias deduped", g.nodes.size() == 1 && g.filesScanned == 1);
        Path big = Files.createTempDirectory("cg-big");
        Files.createDirectories(big.resolve("a"));
        Files.writeString(big.resolve("a/Big.java"),
            "package a; @Service class Big { String s=\"" + "x".repeat(4_500_000) + "\"; }");
        Files.writeString(big.resolve("a/Small.java"), "package a; @Service class Small {}");
        g = new Scanner().scan(big);
        check("fuzz oversized file skipped with warning", g.nodes.containsKey("a.Small")
            && !g.nodes.containsKey("a.Big")
            && g.warnings.stream().anyMatch(w -> w.contains("oversized")));
        g = scanOf(Map.of("a/A.java",
            "package a; @Service class A { char c='{'; void m(){} }"));
        check("char literal brace does not break parsing",
            g.declaredMethods.getOrDefault("a.A", Set.of()).contains("m/0"));
        // nested yaml placeholder resolves in key order
        g = scanOf(Map.of(
            "application.yml", "server:\n  servlet:\n    context-path: /api\n",
            "a/C.java", "package a; @RestController @RequestMapping(\"${server.servlet.context-path}\")"
                + " class C { @GetMapping(\"/x\") void x(){} }"));
        check("nested yaml placeholder resolved", g.nodes.containsKey("GET /api/x"));

        // ---------- CLI validation ----------
        check("cli missing args exit 2", Main.run(new String[]{"scan"}) == 2);
        check("cli unknown command exit 2", Main.run(new String[]{"bogus"}) == 2);
        check("cli nonexistent dir exit 2", Main.run(new String[]{"scan", "/nonexistent-xyz"}) == 2);
        check("cli version exit 0", Main.run(new String[]{"--version"}) == 0);

        // ---------- OpenAPI ----------
        Graph og = new Scanner().scan(Path.of("examples/order-service"));
        String api = OpenApi.render(og, "order-service");
        check("openapi 3.1 skeleton valid shape", api.contains("\"openapi\": \"3.1.0\"")
            && jsonBalanced(api) && api.contains("\"/api/orders/{id}\""));
        check("openapi path param typed", api.contains("\"name\": \"id\", \"in\": \"path\"")
            && api.contains("\"format\": \"int64\""));
        check("openapi request body captured", api.contains("\"requestBody\"")
            && api.contains("\"operationId\": \"OrderController_createOrder\""));
        Graph dup = new Graph();
        Node e1 = dup.node("GET /a/{id}", "endpoint", "GET /a/{id}");
        e1.attrs.put("handler", "A#x");
        Node e2 = dup.node("GET /a/{id}", "endpoint", "GET /a/{id}");
        Node any = dup.node("ANY /b", "endpoint", "ANY /b");
        any.attrs.put("handler", "B#y");
        String dupApi = OpenApi.render(dup, "t");
        check("openapi synthesizes missing path param + ANY verb",
            dupApi.contains("\"name\": \"id\", \"in\": \"path\"") && dupApi.contains("\"/b\"")
            && jsonBalanced(dupApi));
        check("openapi schema types", OpenApi.schema("List<Long>").contains("\"array\"")
            && OpenApi.schema("java.time.LocalDate").contains("\"date\"")
            && OpenApi.schema("OrderDto").contains("x-java-type")
            && OpenApi.schema("Map<String,String>").contains("additionalProperties"));

        // ---------- sequence diagram ----------
        String seq = Main.traceSequence(og, "POST /api/orders");
        check("sequence diagram participants + messages", seq.startsWith("sequenceDiagram")
            && seq.contains("participant p0 as endpoint POST /api/orders")
            && seq.contains("->>") && seq.contains("writes: insertOrder"));
        check("sequence unknown endpoint", Main.traceSequence(og, "nope")
            .contains("no node matches"));

        // ---------- Kotlin ----------
        Graph kg = new Scanner().scan(Path.of("examples/kotlin-order-service"));
        check("kotlin endpoints + medium confidence",
            kg.nodes.containsKey("GET /api/korders/{id}")
            && kg.nodes.containsKey("POST /api/korders")
            && "medium".equals(kg.nodes.get("POST /api/korders").confidence)
            && "kotlin".equals(kg.nodes.get("POST /api/korders").attrs.get("language")));
        check("kotlin constructor injection + calls + table write",
            hasEdge(kg, "OrderController", "OrderService", "injects")
            && hasEdge(kg, "OrderService", "OrderMapper", "calls")
            && hasEdge(kg, "OrderMapper", "table:korders", "writes"));
        check("kotlin trace reaches table",
            Main.trace(kg, "POST /api/korders").contains("table korders"));
        String kapi = OpenApi.render(kg, "k");
        check("kotlin openapi params", kapi.contains("\"name\": \"id\", \"in\": \"path\"")
            && kapi.contains("\"requestBody\"") && jsonBalanced(kapi));
        g = scanOf(Map.of("a/R.kt", "package a\nimport org.springframework.web.reactive.function.server.*\n"
            + "@Configuration class R { fun routes() = coRouter { GET(\"/x\") { ok() } } }"));
        check("kotlin coRouter degrades to warning",
            g.warnings.stream().anyMatch(w -> w.contains("functional routes not extracted")));
        g = scanOf(Map.of("a/X.kt", "package a\n@RestController\nval notAClass = 1\n"));
        check("kotlin unparsed stereotype warns, no guessed node",
            g.nodes.isEmpty() && g.warnings.stream().anyMatch(w -> w.contains("not parsed")));
    }
    static String captureOut(java.util.concurrent.Callable<Integer> body, int[] exit) throws Exception {
        java.io.PrintStream old = System.out;
        java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
        System.setOut(new java.io.PrintStream(buf, true, "UTF-8"));
        try { exit[0] = body.call(); }
        finally { System.setOut(old); }
        return buf.toString("UTF-8");
    }
    static void withStdin(String input, Runnable body) {
        java.io.InputStream old = System.in;
        System.setIn(new java.io.ByteArrayInputStream(input.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        try { body.run(); } finally { System.setIn(old); }
    }

    static void round6() throws Exception {
        int[] exit = new int[1];

        // ---- test-impact: direct / other-method / affected / unrelated ----
        Path proj = dirOf(Map.of(
            "src/main/java/a/OrderService.java",
            "package a;\nimport org.springframework.stereotype.Service;\n@Service\n"
                + "public class OrderService {\n"
                + "    public String create(String body) { return body; }\n"
                + "    public String cancel(String id) { return id; }\n}\n",
            "src/main/java/a/OrderController.java",
            "package a;\nimport org.springframework.web.bind.annotation.*;\n@RestController\n"
                + "public class OrderController {\n"
                + "    private final OrderService service;\n"
                + "    public OrderController(OrderService service) { this.service = service; }\n"
                + "    @PostMapping(\"/orders\") public String create(String body) {\n"
                + "        return service.create(body);\n    }\n}\n",
            "src/test/java/a/OrderServiceTest.java",
            "package a;\nclass OrderServiceTest { void t() { new OrderService().create(\"x\"); } }\n",
            "src/test/java/a/CancelOnlyTest.java",
            "package a;\nclass CancelOnlyTest { void t() { new OrderService().cancel(\"1\"); } }\n",
            "src/test/java/a/OrderControllerTest.java",
            "package a;\nclass OrderControllerTest { OrderController c; }\n",
            "src/test/java/a/UnrelatedTest.java",
            "package a;\nclass UnrelatedTest { void t() {} }\n"));
        Graph g = new Scanner().scan(proj);
        String patch = "diff --git a/src/main/java/a/OrderService.java b/src/main/java/a/OrderService.java\n"
            + "--- a/src/main/java/a/OrderService.java\n+++ b/src/main/java/a/OrderService.java\n"
            + "@@ -5,1 +5,1 @@\n-    public String create(String body) { return body; }\n"
            + "+    public String create(String body) { return body.trim(); }\n";
        DiffImpact.Result r = DiffImpact.analyze(g, proj, DiffImpact.parsePatch(patch));
        check("test-impact direct method test", r.tests.containsKey("a.OrderServiceTest")
            && r.tests.get("a.OrderServiceTest").contains("create"));
        check("test-impact other-method test still listed, labelled",
            r.tests.getOrDefault("a.CancelOnlyTest", "").contains("other methods"));
        check("test-impact affected controller test",
            r.tests.getOrDefault("a.OrderControllerTest", "").contains("affected"));
        check("test-impact unrelated test excluded", !r.tests.containsKey("a.UnrelatedTest"));
        check("test-impact maven command", DiffImpact.mavenTestCommand(r)
            .startsWith("mvn -Dtest=") && DiffImpact.mavenTestCommand(r).contains("a.OrderServiceTest"));
        check("test-impact gradle command", DiffImpact.gradleTestCommand(r)
            .contains("--tests \"a.OrderServiceTest\""));
        check("test-impact in text/markdown/json",
            DiffImpact.renderText(r).contains("affected tests (3)")
            && DiffImpact.renderMarkdown(r).contains("Affected tests (3)")
            && DiffImpact.renderJson(r).contains("\"testCommands\"")
            && DiffImpact.renderJson(r).contains("a.OrderServiceTest"));
        // changed test file itself is listed even if it references nothing
        String testPatch = "diff --git a/src/test/java/a/UnrelatedTest.java b/src/test/java/a/UnrelatedTest.java\n"
            + "--- a/src/test/java/a/UnrelatedTest.java\n+++ b/src/test/java/a/UnrelatedTest.java\n"
            + "@@ -2,1 +2,1 @@\n-class UnrelatedTest { void t() {} }\n+class UnrelatedTest { void t() { } }\n";
        r = DiffImpact.analyze(g, proj, DiffImpact.parsePatch(testPatch));
        check("test-impact changed test file listed",
            r.tests.getOrDefault("a.UnrelatedTest", "").contains("changed"));
        // no tests at all -> no command, not an empty -Dtest=
        Path bare = dirOf(Map.of("src/main/java/a/S.java",
            "package a;\nimport org.springframework.stereotype.Service;\n@Service\n"
                + "public class S { public void go() {} }\n"));
        r = DiffImpact.analyze(new Scanner().scan(bare), bare, DiffImpact.parsePatch(
            "diff --git a/src/main/java/a/S.java b/src/main/java/a/S.java\n"
            + "--- a/src/main/java/a/S.java\n+++ b/src/main/java/a/S.java\n"
            + "@@ -4,1 +4,1 @@\n-public class S { public void go() {} }\n"
            + "+public class S { public void go() { } }\n"));
        check("test-impact none -> null commands", r.tests.isEmpty()
            && DiffImpact.mavenTestCommand(r) == null
            && DiffImpact.renderJson(r).contains("\"maven\": null"));
        // ambiguous simple name needs an import
        Path amb = dirOf(Map.of(
            "src/main/java/b/Dup.java",
            "package b;\nimport org.springframework.stereotype.Service;\n@Service\n"
                + "public class Dup { public void go() {} }\n",
            "src/main/java/c/Dup.java",
            "package c;\nimport org.springframework.stereotype.Service;\n@Service\n"
                + "public class Dup { public void go() {} }\n",
            "src/test/java/z/NoImportTest.java",
            "package z;\nclass NoImportTest { Dup d; }\n",
            "src/test/java/z/WithImportTest.java",
            "package z;\nimport b.Dup;\nclass WithImportTest { Dup d; }\n"));
        r = DiffImpact.analyze(new Scanner().scan(amb), amb, DiffImpact.parsePatch(
            "diff --git a/src/main/java/b/Dup.java b/src/main/java/b/Dup.java\n"
            + "--- a/src/main/java/b/Dup.java\n+++ b/src/main/java/b/Dup.java\n"
            + "@@ -4,1 +4,1 @@\n-public class Dup { public void go() {} }\n"
            + "+public class Dup { public void go() { } }\n"));
        check("test-impact ambiguous name needs import",
            r.tests.containsKey("z.WithImportTest") && !r.tests.containsKey("z.NoImportTest"));

        // ---- graph-diff ----
        Path gd = Files.createTempDirectory("cg-graphdiff");
        Path oldJson = gd.resolve("old.json"), newJson = gd.resolve("new.json");
        Files.writeString(oldJson, "{\"nodes\":["
            + "{\"id\":\"GET /a\",\"kind\":\"endpoint\",\"label\":\"GET /a\",\"attrs\":{\"handler\":\"C#a\"}},"
            + "{\"id\":\"table:orders\",\"kind\":\"table\",\"label\":\"orders\",\"attrs\":{}},"
            + "{\"id\":\"a.S\",\"kind\":\"service\",\"label\":\"S\",\"attrs\":{\"file\":\"S.java\"}}],"
            + "\"edges\":[{\"from\":\"GET /a\",\"to\":\"a.S\",\"kind\":\"handled-by\",\"label\":\"a\","
            + "\"toMethod\":\"a/0\"}]}");
        Files.writeString(newJson, "{\"nodes\":["
            + "{\"id\":\"GET /a\",\"kind\":\"endpoint\",\"label\":\"GET /a\",\"attrs\":{\"handler\":\"C#a\"}},"
            + "{\"id\":\"POST /b\",\"kind\":\"endpoint\",\"label\":\"POST /b\",\"attrs\":{}},"
            + "{\"id\":\"table:orders\",\"kind\":\"table\",\"label\":\"orders\",\"attrs\":{}},"
            + "{\"id\":\"table:items\",\"kind\":\"table\",\"label\":\"items\",\"attrs\":{}},"
            + "{\"id\":\"a.S\",\"kind\":\"service\",\"label\":\"S\",\"attrs\":{\"file\":\"S2.java\"}}],"
            + "\"edges\":[]}");
        GraphDiff.Result dr = GraphDiff.diff(GraphDiff.load(oldJson), GraphDiff.load(newJson));
        check("graph-diff added endpoint/table", dr.addedKind("endpoint").size() == 1
            && dr.addedKind("table").size() == 1 && dr.removedNodes.isEmpty());
        check("graph-diff changed attrs + removed edge", dr.changedNodes.size() == 1
            && dr.changedNodes.get(0).contains("file: S.java -> S2.java")
            && dr.removedEdges.size() == 1 && dr.addedEdges.isEmpty());
        check("graph-diff markdown/json", GraphDiff.renderMarkdown(dr, "old", "new")
                .contains("Endpoints added (1)")
            && GraphDiff.renderJson(dr).contains("\"addedNodes\""));
        String out = captureOut(() -> Main.run(new String[]{
            "graph-diff", oldJson.toString(), newJson.toString(), "--format", "markdown"}), exit);
        check("cli graph-diff markdown", exit[0] == 0 && out.contains("architecture change"));
        captureOut(() -> Main.run(new String[]{
            "graph-diff", oldJson.toString(), newJson.toString(), "--fail-on-change"}), exit);
        check("cli graph-diff fail-on-change exit 1", exit[0] == 1);
        out = captureOut(() -> Main.run(new String[]{
            "graph-diff", oldJson.toString(), oldJson.toString(), "--fail-on-change"}), exit);
        check("cli graph-diff identical exit 0", exit[0] == 0 && out.contains("no architecture change"));
        Path badJson = gd.resolve("bad.json");
        Files.writeString(badJson, "{not json");
        captureOut(() -> Main.run(new String[]{
            "graph-diff", badJson.toString(), newJson.toString()}), exit);
        check("cli graph-diff malformed exit 2", exit[0] == 2);
        captureOut(() -> Main.run(new String[]{
            "graph-diff", gd.resolve("missing.json").toString(), newJson.toString()}), exit);
        check("cli graph-diff missing file exit 2", exit[0] == 2);

        // ---- dead-code ----
        Path dead = dirOf(Map.of(
            "src/main/java/a/Svc.java",
            "package a;\nimport org.springframework.stereotype.Service;\n@Service\n"
                + "public class Svc {\n"
                + "    public String used() { return helper(); }\n"
                + "    public String orphan() { return \"x\"; }\n"
                + "    private String helper() { return \"h\"; }\n"
                + "    public String getName() { return \"n\"; }\n"
                + "    public void init() {}\n}\n",
            "src/main/java/a/Ctrl.java",
            "package a;\nimport org.springframework.web.bind.annotation.*;\n@RestController\n"
                + "public class Ctrl {\n    private final Svc svc;\n"
                + "    public Ctrl(Svc svc) { this.svc = svc; }\n"
                + "    @GetMapping(\"/x\") public String x() { return svc.used(); }\n}\n",
            "src/main/java/a/Lonely.java",
            "package a;\nimport org.springframework.stereotype.Component;\n@Component\n"
                + "public class Lonely { public void never() {} }\n",
            "src/main/java/a/OrderMapper.java",
            "package a;\nimport org.apache.ibatis.annotations.Mapper;\n@Mapper\n"
                + "public interface OrderMapper {\n"
                + "    @org.apache.ibatis.annotations.Select(\"select * from orders\")\n"
                + "    java.util.List<String> findAll();\n"
                + "    @org.apache.ibatis.annotations.Select(\"select * from orders where id=#{id}\")\n"
                + "    String findOne(long id);\n}\n",
            "src/main/java/a/UsesMapper.java",
            "package a;\nimport org.springframework.stereotype.Service;\n@Service\n"
                + "public class UsesMapper {\n    private final OrderMapper mapper;\n"
                + "    public UsesMapper(OrderMapper mapper) { this.mapper = mapper; }\n"
                + "    public java.util.List<String> all() { return mapper.findAll(); }\n}\n"));
        DeadCode.Result dc = DeadCode.analyze(new Scanner().scan(dead));
        check("dead-code orphan method found, used/helper not",
            dc.unusedMethods.stream().anyMatch(f -> f.method().startsWith("orphan"))
            && dc.unusedMethods.stream().noneMatch(f -> f.method().startsWith("used"))
            && dc.unusedMethods.stream().noneMatch(f -> f.method().startsWith("helper")));
        check("dead-code accessor/lifecycle skipped",
            dc.unusedMethods.stream().noneMatch(f -> f.method().startsWith("getName"))
            && dc.unusedMethods.stream().noneMatch(f -> f.method().startsWith("init"))
            && dc.skippedFramework >= 2);
        check("dead-code unreached bean", dc.unreachedBeans.stream()
            .anyMatch(f -> f.label().equals("Lonely"))
            && dc.unreachedBeans.stream().noneMatch(f -> f.label().equals("Svc")));
        check("dead-code unused mapper statement only",
            dc.unusedStatements.size() == 1
            && dc.unusedStatements.get(0).method().startsWith("findOne"));
        check("dead-code findings carry confidence+reason",
            dc.unusedMethods.stream().allMatch(f -> !f.confidence().isBlank()
                && f.reason().contains("reflection")));
        check("dead-code renderers", DeadCode.renderText(dc).contains("report only")
            && DeadCode.renderMarkdown(dc).contains("Unused methods")
            && DeadCode.renderJson(dc).contains("\"unusedStatements\""));
        // @Transactional(rollbackFor = Exception.class) must not make the
        // method look like a nested type declaration
        Graph txg = scanOf(Map.of(
            "a/M.java", "package a;\nimport org.apache.ibatis.annotations.Mapper;\n"
                + "@Mapper public interface M { int insertJob(String j); }\n",
            "a/S.java", "package a;\nimport org.springframework.stereotype.Service;\n"
                + "import org.springframework.transaction.annotation.Transactional;\n"
                + "@Service public class S {\n    private M jobMapper;\n"
                + "    @Transactional(rollbackFor = Exception.class)\n"
                + "    public int insertJob(String job) throws Exception {\n"
                + "        return jobMapper.insertJob(job);\n    }\n}\n"));
        check("rollbackFor Exception.class method still scanned",
            hasEdge(txg, "a.S", "a.M", "calls"));
        out = captureOut(() -> Main.run(new String[]{"dead-code", "examples/order-service"}), exit);
        check("cli dead-code fixture clean", exit[0] == 0 && out.contains("0 findings"));

        // ---- profile view / diff ----
        Path prof = dirOf(Map.of(
            "src/main/resources/application.yml",
            "app:\n  cache:\n    enabled: \"false\"\n  feature: \"true\"\n",
            "src/main/resources/application-prod.yml",
            "app:\n  cache:\n    enabled: \"true\"\n",
            "src/main/java/a/Always.java",
            "package a;\nimport org.springframework.stereotype.Service;\n@Service\n"
                + "public class Always {}\n",
            "src/main/java/a/DevOnly.java",
            "package a;\nimport org.springframework.stereotype.Service;\n"
                + "import org.springframework.context.annotation.Profile;\n"
                + "@Service @Profile(\"dev\") public class DevOnly {}\n",
            "src/main/java/a/NotProd.java",
            "package a;\nimport org.springframework.stereotype.Service;\n"
                + "import org.springframework.context.annotation.Profile;\n"
                + "@Service @Profile(\"!prod\") public class NotProd {}\n",
            "src/main/java/a/CacheSvc.java",
            "package a;\nimport org.springframework.stereotype.Service;\n"
                + "import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;\n"
                + "@Service @ConditionalOnProperty(name = \"app.cache.enabled\", havingValue = \"true\")\n"
                + "public class CacheSvc {}\n",
            "src/main/java/a/FeatureSvc.java",
            "package a;\nimport org.springframework.stereotype.Service;\n"
                + "import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;\n"
                + "@Service @ConditionalOnProperty(prefix = \"app\", name = \"feature\")\n"
                + "public class FeatureSvc {}\n",
            "src/main/java/a/MissingSvc.java",
            "package a;\nimport org.springframework.stereotype.Service;\n"
                + "import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;\n"
                + "@Service @ConditionalOnProperty(name = \"app.absent\", matchIfMissing = true)\n"
                + "public class MissingSvc {}\n",
            "src/main/java/a/DevCtrl.java",
            "package a;\nimport org.springframework.web.bind.annotation.*;\n"
                + "import org.springframework.context.annotation.Profile;\n"
                + "@RestController @Profile(\"dev\") public class DevCtrl {\n"
                + "    @GetMapping(\"/dev\") public String dev() { return \"d\"; }\n}\n"));
        Graph pg = new Scanner().scan(prof);
        Profiles.View dev = Profiles.view(pg, "dev");
        Profiles.View prod = Profiles.view(pg, "prod");
        check("profile @Profile dev only", dev.active.contains("a.DevOnly")
            && prod.inactive.contains("a.DevOnly"));
        check("profile @Profile !prod", dev.active.contains("a.NotProd")
            && prod.inactive.contains("a.NotProd"));
        check("profile conditional overlay prod wins", prod.active.contains("a.CacheSvc")
            && dev.inactive.contains("a.CacheSvc"));
        check("profile conditional prefix+bare true", dev.active.contains("a.FeatureSvc")
            && prod.active.contains("a.FeatureSvc"));
        check("profile matchIfMissing", dev.active.contains("a.MissingSvc"));
        check("profile endpoint follows handler", dev.active.contains("GET /dev")
            && prod.inactive.contains("GET /dev"));
        Profiles.Diff pd = Profiles.diff(pg, "dev", "prod");
        check("profile diff only-dev/only-prod", pd.onlyA.contains("a.DevOnly")
            && pd.onlyA.contains("GET /dev") && pd.onlyB.contains("a.CacheSvc")
            && pd.both.contains("a.Always"));
        check("profile expr parser", Profiles.evalProfileExpr("\"dev & !prod\"", "dev")
            && !Profiles.evalProfileExpr("\"dev & !prod\"", "prod")
            && Profiles.evalProfileExpr("{\"dev\", \"test\"}", "test")
            && Profiles.evalProfileExpr("\"(dev | test) & !prod\"", "test")
            && Profiles.evalProfileExpr("\"dev &&\"", "dev") == null);
        out = captureOut(() -> Main.run(new String[]{
            "scan", prof.toString(), "--profile", "dev,prod"}), exit);
        check("cli scan --profile diff", exit[0] == 0 && out.contains("only in dev")
            && out.contains("a.CacheSvc"));
        out = captureOut(() -> Main.run(new String[]{
            "scan", prof.toString(), "--profile", "prod"}), exit);
        check("cli scan --profile single", exit[0] == 0 && out.contains("inactive under prod"));
        captureOut(() -> Main.run(new String[]{
            "scan", prof.toString(), "--profile", "dev", "--format", "mermaid"}), exit);
        check("cli scan --profile+format exit 2", exit[0] == 2);
    }

    static void round7() throws Exception {
        // ---- security-scan ----
        Path sec = dirOf(Map.of(
            "src/main/java/a/Ctrl.java",
            "package a;\nimport org.springframework.web.bind.annotation.*;\n"
                + "import org.springframework.security.access.prepost.PreAuthorize;\n"
                + "@RestController public class Ctrl {\n"
                + "    @PostMapping(\"/guarded\") @PreAuthorize(\"hasRole('ADMIN')\")\n"
                + "    public String guarded() { return \"g\"; }\n"
                + "    @PostMapping(\"/bare\") public String bare() { return \"b\"; }\n"
                + "    @DeleteMapping(\"/open\") @jakarta.annotation.security.PermitAll\n"
                + "    public String open() { return \"o\"; }\n"
                + "    @PostMapping(\"/login\") public String login() { return \"l\"; }\n"
                + "    @GetMapping(\"/read\") public String read() { return \"r\"; }\n}\n",
            "src/main/java/a/Leaky.java",
            "package a;\nimport org.springframework.stereotype.Service;\n@Service\n"
                + "public class Leaky {\n"
                + "    private static final org.slf4j.Logger log = null;\n"
                + "    private String apiKey = \"sk-live-9f27ac41bd\";\n"
                + "    private String password = \"${DB_PASSWORD}\";\n"
                + "    public void go(String password, String token) {\n"
                + "        log.info(\"login password={} token={}\", password, token);\n"
                + "        log.info(\"masked password={}\", mask(password));\n"
                + "    }\n    String mask(String s) { return \"***\"; }\n}\n",
            "src/main/resources/mapper/UserMapper.xml",
            "<mapper namespace=\"a.UserMapper\">\n"
                + "  <select id=\"find\">select * from sys_user where name = '${name}'</select>\n"
                + "  <select id=\"list\">select * from sys_user order by ${col}</select>\n"
                + "</mapper>\n",
            "pom.xml",
            "<project><properties><poi.version>5.0</poi.version></properties>"
                + "<dependency><version>${poi.version}</version></dependency></project>\n",
            "src/main/resources/application.yml",
            "token:\n  secret: abcdef1234567890\ndb:\n  password: ${DB_PASSWORD}\n"));
        SecurityScan.Result sr = SecurityScan.analyze(
            new Scanner().scan(sec), sec, Set.of());
        check("security guarded write endpoint not flagged, bare is",
            sr.findings.stream().noneMatch(f -> f.location().contains("/guarded"))
            && sr.findings.stream().anyMatch(f -> f.location().contains("/bare")
                && f.severity().equals("high")));
        check("security PermitAll medium, login low, GET ignored",
            sr.findings.stream().anyMatch(f -> f.location().contains("/open")
                && f.severity().equals("medium"))
            && sr.findings.stream().anyMatch(f -> f.location().contains("/login")
                && f.severity().equals("low"))
            && sr.findings.stream().noneMatch(f -> f.location().contains("/read")));
        check("security ${} value high, order-by medium, pom ignored",
            sr.count("sql-substitution") == 2
            && sr.findings.stream().anyMatch(f -> f.category().equals("sql-substitution")
                && f.severity().equals("high") && f.detail().contains("find"))
            && sr.findings.stream().anyMatch(f -> f.category().equals("sql-substitution")
                && f.severity().equals("medium")));
        check("security sensitive log flagged, masked not",
            sr.count("sensitive-log") == 1);
        check("security hardcoded secrets java+config, placeholder ignored",
            sr.count("hardcoded-secret") == 2);
        String secOut = SecurityScan.renderText(sr) + SecurityScan.renderMarkdown(sr)
            + SecurityScan.renderJson(sr);
        check("security secret values never printed",
            !secOut.contains("sk-live-9f27ac41bd") && !secOut.contains("abcdef1234567890")
            && secOut.contains("value not shown"));
        // with a security config present, bare writes drop to medium
        Path secCfg = dirOf(Map.of(
            "src/main/java/a/Cfg.java",
            "package a;\nimport org.springframework.context.annotation.*;\n"
                + "import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;\n"
                + "@Configuration @EnableWebSecurity public class Cfg {}\n",
            "src/main/java/a/Ctrl.java",
            "package a;\nimport org.springframework.web.bind.annotation.*;\n"
                + "@RestController public class Ctrl {\n"
                + "    @PostMapping(\"/bare\") public String bare() { return \"b\"; }\n}\n"));
        SecurityScan.Result sr2 = SecurityScan.analyze(
            new Scanner().scan(secCfg), secCfg, Set.of());
        check("security config present -> bare write medium",
            sr2.securityConfig && sr2.findings.stream().anyMatch(
                f -> f.location().contains("/bare") && f.severity().equals("medium")));
        int[] exit = new int[1];
        String out = captureOut(() -> Main.run(new String[]{
            "security-scan", sec.toString(), "--format", "json"}), exit);
        check("cli security-scan json", exit[0] == 0 && jsonBalanced(out.trim())
            && out.contains("\"sql-substitution\""));

        // ---- hotspots + tx-report ----
        Path hot = dirOf(Map.of(
            "src/main/java/a/AMapper.java",
            "package a;\nimport org.apache.ibatis.annotations.*;\n@Mapper\n"
                + "public interface AMapper {\n"
                + "    @Insert(\"insert into alpha(id) values(#{id})\") int insA(long id);\n"
                + "    @Insert(\"insert into beta(id) values(#{id})\") int insB(long id);\n}\n",
            "src/main/java/a/Svc.java",
            "package a;\nimport org.springframework.stereotype.Service;\n"
                + "import org.springframework.transaction.annotation.Transactional;\n@Service\n"
                + "public class Svc {\n    private final AMapper mapper;\n"
                + "    public Svc(AMapper mapper) { this.mapper = mapper; }\n"
                + "    public void both(long id) { mapper.insA(id); mapper.insB(id); }\n"
                + "    @Transactional public void safe(long id) { mapper.insA(id); }\n"
                + "    public void shared() {}\n}\n",
            "src/main/java/a/Ctrl.java",
            "package a;\nimport org.springframework.web.bind.annotation.*;\n"
                + "@RestController public class Ctrl {\n    private final Svc svc;\n"
                + "    public Ctrl(Svc svc) { this.svc = svc; }\n"
                + "    @PostMapping(\"/both\") public void both() { svc.both(1); svc.shared(); }\n"
                + "    @PostMapping(\"/safe\") public void safe() { svc.safe(1); svc.shared(); }\n}\n"));
        Graph hg = new Scanner().scan(hot);
        Reports.Hotspots h = Reports.hotspots(hg, 5);
        check("hotspots table alpha reached by 2 endpoints",
            h.tables.stream().anyMatch(r -> r.label().contains("alpha") && r.count() == 2)
            && h.tables.stream().anyMatch(r -> r.label().contains("beta") && r.count() == 1));
        check("hotspots shared method called twice, controller not crowned",
            h.methods.stream().anyMatch(r -> r.label().contains("shared") && r.count() == 2)
            && h.classes.stream().noneMatch(r -> r.label().contains("Ctrl")));
        check("hotspots renderers", Reports.hotspotsText(h, 5).contains("hotspots")
            && Reports.hotspotsMarkdown(h, 5).contains("Most called methods")
            && jsonBalanced(Reports.hotspotsJson(h).trim()));
        Reports.TxResult tx = Reports.txReport(hg);
        check("tx multi-table chain without @Transactional flagged",
            tx.findings.size() == 2
            && tx.findings.stream().allMatch(f -> f.entry().equals("POST /both")
                && f.tablesWritten() == 2));
        check("tx covered chain not flagged",
            tx.findings.stream().noneMatch(f -> f.entry().equals("POST /safe"))
            && tx.writeChains == 2 && tx.coveredChains == 1);
        check("tx renderers", Reports.txText(tx).contains("without @Transactional")
            && Reports.txMarkdown(tx).contains("POST /both")
            && jsonBalanced(Reports.txJson(tx).trim()));
        out = captureOut(() -> Main.run(new String[]{
            "hotspots", hot.toString(), "--top", "3"}), exit);
        check("cli hotspots", exit[0] == 0 && out.contains("top 3"));
        out = captureOut(() -> Main.run(new String[]{
            "tx-report", hot.toString(), "--format", "markdown"}), exit);
        check("cli tx-report markdown", exit[0] == 0 && out.contains("tx-report"));
    }

    static void round8() throws Exception {
        // ---- SQL built by concatenation ----
        Path concat = dirOf(Map.of(
            "src/main/java/a/Repo.java",
            "package a;\nimport org.springframework.jdbc.core.JdbcTemplate;\n"
                + "import java.sql.*;\npublic class Repo {\n"
                + "    private JdbcTemplate jdbc;\n"
                + "    private static final String COLS = \"id, name\";\n"
                + "    Object inline(String name) {\n"
                + "        return jdbc.queryForList(\"select * from sys_user where name = '\" + name + \"'\");\n"
                + "    }\n"
                + "    Object viaVar(String name) {\n"
                + "        String sql = \"select * from sys_user where name = '\" + name + \"'\";\n"
                + "        return jdbc.query(sql, (rs, i) -> rs.getString(1));\n"
                + "    }\n"
                + "    Object multiLine(long id) {\n"
                + "        return jdbc.queryForObject(\n"
                + "            \"select * from sys_user \"\n"
                + "                + \"where id = \" + id, String.class);\n"
                + "    }\n"
                + "    Object formatted(String name) {\n"
                + "        return jdbc.queryForList(String.format(\n"
                + "            \"select * from sys_user where name = '%s'\", name));\n"
                + "    }\n"
                + "    Object builder(String name) {\n"
                + "        StringBuilder sb = new StringBuilder(\"select * from sys_user where name = '\");\n"
                + "        sb.append(name);\n"
                + "        return jdbc.queryForList(sb.toString());\n"
                + "    }\n"
                + "    int stmt(Connection conn, String name) throws Exception {\n"
                + "        Statement st = conn.createStatement();\n"
                + "        return st.executeUpdate(\"delete from sys_user where name = '\" + name + \"'\");\n"
                + "    }\n"
                + "    Object safe(long id, String name) {\n"
                + "        jdbc.queryForList(\"select \" + COLS + \" from sys_user where id = ?\", id);\n"
                + "        jdbc.update(\"update sys_user set name = ? where id = ?\", name, id);\n"
                + "        return jdbc.queryForList(\"select * from sys_user\" + \" order by id\");\n"
                + "    }\n"
                + "    void notSql(String name) {\n"
                + "        System.out.println(\"hello \" + name);\n"
                + "    }\n}\n",
            "src/main/kotlin/a/KRepo.kt",
            "package a\nimport org.springframework.jdbc.core.JdbcTemplate\n"
                + "class KRepo(private val jdbc: JdbcTemplate) {\n"
                + "    fun find(name: String) =\n"
                + "        jdbc.queryForList(\"select * from sys_user where name = '$name'\")\n"
                + "    fun safe(id: Long) =\n"
                + "        jdbc.queryForList(\"select * from sys_user where id = ?\", id)\n}\n"));
        SecurityScan.Result cr = SecurityScan.analyze(
            new Scanner().scan(concat), concat, Set.of());
        check("security sql-concat inline/var/multiline/format/builder/stmt/kotlin",
            cr.count("sql-concatenation") == 7);
        check("security sql-concat all high with placeholder advice",
            cr.findings.stream().filter(f -> f.category().equals("sql-concatenation"))
                .allMatch(f -> f.severity().equals("high")
                    && f.detail().contains("placeholders")));
        check("security sql-concat var names the build line",
            cr.findings.stream().anyMatch(f -> f.detail().contains("built by concatenation at line")));
        check("security sql-concat summary counts it",
            SecurityScan.summary(cr).contains("7 concatenated SQL"));
        int[] exit = new int[1];
        String out = captureOut(() -> Main.run(new String[]{
            "security-scan", concat.toString(), "--format", "json"}), exit);
        check("cli security-scan json has sql-concatenation",
            exit[0] == 0 && out.contains("\"sql-concatenation\""));

        // ---- graph.html: cinnabar palette, empty state, print ----
        String empty = Html.render(new Graph(), "empty-proj");
        check("html empty state", empty.contains("empty-state")
            && empty.contains("No Spring nodes found"));
        String html = Html.render(new Scanner().scan(Path.of("examples/order-service")),
            "order-service");
        check("html cinnabar palette, no CDN", html.contains("#c8402a")
            && !html.contains("https://cdn") && !html.contains("src=\"http"));
        check("html print styles hide chrome",
            html.contains("@media print") && html.contains("header,#sidebar{display:none}"));
        check("html counts line", html.contains("15 nodes"));
    }

    static void round9() throws Exception {
        // ---- AOP pointcuts ----
        Graph g = scanOf(Map.of(
            "a/OrderService.java", """
                package a;
                import org.springframework.stereotype.Service;
                @Service public class OrderService {
                    @Log public String placeOrder(String item) { return item; }
                    public String cancel(String id) { return id; }
                }""",
            "a/UserService.java", """
                package a;
                import org.springframework.stereotype.Service;
                @Service("userSvc") public class UserService {
                    public String find(String id) { return id; }
                }""",
            "a/Log.java", "package a; public @interface Log {}",
            "a/LogAspect.java", """
                package a;
                import org.aspectj.lang.annotation.*;
                import org.springframework.stereotype.Component;
                @Aspect @Component public class LogAspect {
                    @Pointcut("execution(* a.OrderService.placeOrder(..))")
                    public void orders() {}
                    @Around("orders()") public Object around(Object p) { return p; }
                    @Before("@annotation(a.Log)") public void before() {}
                    @After("within(a.UserService)") public void after() {}
                    @AfterReturning("bean(userSvc)") public void afterRet() {}
                    @AfterThrowing("execution(* a..*Service.*(..)) && !execution(* a.OrderService.cancel(..))")
                    public void afterThrow() {}
                    @Before("args(String)") public void unsupported() {}
                }"""));
        check("aop named pointcut intercepts method",
            g.edges.values().stream().anyMatch(e -> e.kind.equals("intercepts")
                && e.from.equals("a.LogAspect") && e.to.equals("a.OrderService")
                && "placeOrder/1".equals(e.toMethod) && e.label.contains("@Around")));
        check("aop @annotation intercepts annotated method",
            g.edges.values().stream().anyMatch(e -> e.kind.equals("intercepts")
                && e.label.contains("@Before") && "placeOrder/1".equals(e.toMethod)));
        check("aop within intercepts class",
            g.edges.values().stream().anyMatch(e -> e.kind.equals("intercepts")
                && e.to.equals("a.UserService") && e.toMethod == null
                && e.label.contains("@After ")));
        check("aop bean() intercepts named bean",
            g.edges.values().stream().anyMatch(e -> e.kind.equals("intercepts")
                && e.to.equals("a.UserService") && e.label.contains("@AfterReturning")));
        check("aop wildcard execution minus negation",
            g.edges.values().stream().anyMatch(e -> e.kind.equals("intercepts")
                && e.label.contains("@AfterThrowing") && e.to.equals("a.UserService"))
            && g.edges.values().stream().noneMatch(e -> e.kind.equals("intercepts")
                && e.label.contains("@AfterThrowing") && "cancel/1".equals(e.toMethod)));
        check("aop unsupported designator warns, no guess",
            g.warnings.stream().anyMatch(w -> w.contains("unresolved pointcut")
                && w.contains("args(String)")));
        check("aop trace shows aspect in chain",
            Main.trace(g, "a.OrderService").contains("intercepted-by")
            && Main.trace(g, "a.OrderService").contains("LogAspect"));
        check("aop impact of target includes aspect",
            Main.impact(g, "a.OrderService").contains("LogAspect"));

        // ---- reflection ----
        g = scanOf(Map.of(
            "a/Target.java", """
                package a;
                import org.springframework.stereotype.Service;
                @Service public class Target {
                    public String save(String x) { return x; }
                    public String name;
                }""",
            "a/Caller.java", """
                package a;
                import java.lang.reflect.Method;
                import org.springframework.stereotype.Component;
                @Component public class Caller {
                    public Object go(String dynamic) throws Exception {
                        Class<?> c = Class.forName("a.Target");
                        Method m = c.getMethod("save", String.class);
                        Object inst = c.getDeclaredConstructor().newInstance();
                        c.getField("name");
                        Class.forName("com.external.Thing").getMethod("run");
                        Class.forName(dynamic);
                        return m.invoke(inst, "x");
                    }
                }"""));
        check("reflection getMethod literal edge",
            g.edges.values().stream().anyMatch(e -> e.kind.equals("reflects")
                && e.from.equals("a.Caller") && e.to.equals("a.Target")
                && "save/1".equals(e.toMethod)));
        check("reflection invoke tracked to origin",
            g.edges.values().stream().anyMatch(e -> e.kind.equals("reflects")
                && e.label.contains("invoke")));
        check("reflection newInstance edge",
            g.edges.values().stream().anyMatch(e -> e.kind.equals("reflects")
                && e.label.equals("newInstance") && e.to.equals("a.Target")));
        check("reflection getField edge",
            g.edges.values().stream().anyMatch(e -> e.kind.equals("reflects")
                && e.label.contains("getField")));
        check("reflection external class node medium",
            g.nodes.containsKey("com.external.Thing")
            && g.nodes.get("com.external.Thing").confidence.equals("medium"));
        check("reflection dynamic forName warns",
            g.warnings.stream().anyMatch(w -> w.contains("dynamic Class.forName")));

        // ---- runtime merge: conflict matrix ----
        Map<String, String> demoFiles = Map.of(
            "demo/PayService.java", "package demo; public interface PayService { String pay(String i); }",
            "demo/OldPayService.java", """
                package demo;
                import org.springframework.stereotype.Service;
                import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
                @Service @ConditionalOnProperty(name="pay.impl", havingValue="old")
                public class OldPayService implements PayService {
                    public String pay(String i) { return "old"; } }""",
            "demo/NewPayService.java", """
                package demo;
                import org.springframework.stereotype.Service;
                import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
                @Service @ConditionalOnProperty(name="pay.impl", havingValue="new")
                public class NewPayService implements PayService {
                    public String pay(String i) { return "new"; } }""",
            "demo/OrderService.java", """
                package demo;
                import org.springframework.stereotype.Service;
                @Service public class OrderService {
                    private final PayService payService;
                    public OrderService(PayService p) { this.payService = p; }
                    public String placeOrder(String i) { return payService.pay(i); } }""",
            "demo/LogAspect.java", """
                package demo;
                import org.aspectj.lang.annotation.*;
                import org.springframework.stereotype.Component;
                @Aspect @Component public class LogAspect {
                    @Around("execution(* demo.OrderService.placeOrder(..))")
                    public Object log(Object p) { return p; } }""");
        Path demoDir = dirOf(demoFiles);
        String runtimeJson = """
            {"tool":"cinnagraph","runtimeVersion":1,"generatedAt":%d,
             "activeProfiles":[],
             "beans":[
               {"name":"orderService","className":"demo.OrderService",
                "actualClass":"demo.OrderService$$SpringCGLIB$$0","proxy":"cglib",
                "targetClass":"demo.OrderService","instantiated":"true"},
               {"name":"newPayService","className":"demo.NewPayService",
                "actualClass":"demo.NewPayService","proxy":"none",
                "targetClass":"demo.NewPayService","instantiated":"true"},
               {"name":"logAspect","className":"demo.LogAspect",
                "actualClass":"demo.LogAspect","proxy":"none",
                "targetClass":"demo.LogAspect","instantiated":"true"}],
             "intercepts":[{"aspectClass":"demo.LogAspect",
                "targetClass":"demo.OrderService","method":"placeOrder/1"}],
             "dependencies":{"orderService":["newPayService"]},
             "loadedProxies":[],"warnings":[]}
            """.formatted(System.currentTimeMillis());
        Path runtimeFile = Files.createTempFile("cg-runtime", ".json");
        Files.writeString(runtimeFile, runtimeJson);
        Graph merged = new Scanner().scan(demoDir);
        Map<String, Integer> report = RuntimeMerge.merge(merged, runtimeFile, 168);
        check("merge intercepts confirmed both",
            merged.edges.values().stream().anyMatch(e -> e.kind.equals("intercepts")
                && e.provenance.equals("both")));
        check("merge chosen impl both, unchosen superseded",
            merged.edges.values().stream().anyMatch(e -> e.kind.equals("implemented-by")
                && e.to.equals("demo.NewPayService") && e.provenance.equals("both"))
            && merged.edges.values().stream().noneMatch(e -> e.kind.equals("implemented-by")
                && e.to.equals("demo.OldPayService"))
            && merged.conflicts.stream().anyMatch(c -> c.get("to").equals("demo.OldPayService")));
        check("merge injection resolved to impl, interface edge superseded",
            merged.edges.values().stream().anyMatch(e -> e.kind.equals("injects")
                && e.to.equals("demo.NewPayService") && e.provenance.equals("runtime"))
            && merged.conflicts.stream().anyMatch(c -> c.get("kind").equals("injects")));
        check("merge absent conditional bean marked",
            "true".equals(merged.nodes.get("demo.OldPayService").attrs.get("runtimeAbsent")));
        check("merge proxy recorded on node",
            "cglib".equals(merged.nodes.get("demo.OrderService").attrs.get("runtimeProxy"))
            && merged.nodes.get("demo.OrderService").provenance.equals("both"));
        check("merge report counts add up",
            report.get("both") + report.get("runtimeOnly") + report.get("staticOnly")
                == merged.edges.size() && report.get("conflicts") == merged.conflicts.size());
        check("merge json has provenance/conflicts/merge",
            Json.graph(merged, "x").contains("\"provenance\": \"both\"")
            && Json.graph(merged, "x").contains("\"conflicts\"")
            && Json.graph(merged, "x").contains("\"merge\""));

        // rejection matrix: corrupt / wrong version / stale / wrong project / no beans
        check("merge rejects corrupt file", rejectsMerge(demoDir, "{not json"));
        check("merge rejects wrong version", rejectsMerge(demoDir,
            runtimeJson.replace("\"runtimeVersion\":1", "\"runtimeVersion\":2")));
        check("merge rejects stale file", rejectsMerge(demoDir,
            runtimeJson.replaceFirst("\"generatedAt\":\\d+",
                "\"generatedAt\":" + (System.currentTimeMillis() - 30L * 24 * 3600_000))));
        check("merge rejects other project", rejectsMerge(demoDir,
            runtimeJson.replace("demo.", "other.")));
        check("merge rejects empty beans", rejectsMerge(demoDir,
            "{\"tool\":\"cinnagraph\",\"runtimeVersion\":1,\"generatedAt\":"
                + System.currentTimeMillis() + ",\"beans\":[]}"));

        // CLI: corrupt runtime -> exit 2, no graph written
        Path badRuntime = Files.createTempFile("cg-bad-runtime", ".json");
        Files.writeString(badRuntime, "{broken");
        Path cliOut = Files.createTempDirectory("cg-runtime-out");
        int[] exit = new int[1];
        captureOut(() -> Main.run(new String[]{"scan", demoDir.toString(),
            "--out", cliOut.toString(), "--runtime", badRuntime.toString()}), exit);
        check("cli corrupt runtime exit 2, no half-merged graph",
            exit[0] == 2 && !Files.exists(cliOut.resolve("graph.json")));
        String scanOut = captureOut(() -> Main.run(new String[]{"scan", demoDir.toString(),
            "--out", cliOut.toString(), "--runtime", runtimeFile.toString()}), exit);
        check("cli runtime merge prints report",
            exit[0] == 0 && scanOut.contains("runtime merge: both=")
            && Files.exists(cliOut.resolve("graph.json")));

        // ---- agent bytecode injection on a synthetic context class ----
        agentInjection();
        agentDump();
    }

    static boolean rejectsMerge(Path dir, String json) throws Exception {
        Path f = Files.createTempFile("cg-runtime-reject", ".json");
        Files.writeString(f, json);
        try {
            RuntimeMerge.merge(new Scanner().scan(dir), f, 168);
            return false;
        } catch (java.io.IOException e) {
            return true;
        }
    }

    static void agentInjection() throws Exception {
        Path dir = Files.createTempDirectory("cg-agent-fixture");
        Path src = dir.resolve("FakeContext.java");
        Files.writeString(src, """
            public class FakeContext {
                public int refresh() { return 0; }
                public void refresh() {
                    int sum = 0;
                    for (int i = 0; i < 3; i++) sum += i;
                    try {
                        switch (sum) {
                            case 0 -> sum = -1;
                            case 3 -> sum = 30;
                            default -> sum = 99;
                        }
                    } catch (RuntimeException e) { sum = -2; }
                    if (sum != 30) throw new IllegalStateException("sum=" + sum);
                }
                public void finishRefresh() { }
            }""".replace("public int refresh() { return 0; }", ""));
        javax.tools.JavaCompiler compiler = javax.tools.ToolProvider.getSystemJavaCompiler();
        int rc = compiler.run(null, null, null, "-d", dir.toString(), src.toString());
        check("agent fixture compiles", rc == 0);
        byte[] original = Files.readAllBytes(dir.resolve("FakeContext.class"));
        byte[] patched = RuntimeAgent.injectOnContext(
            RuntimeAgent.injectOnContext(original, "refresh", "onContext"),
            "finishRefresh", "onReady");
        RuntimeState.context = null;
        ClassLoader loader = new ClassLoader(Tests.class.getClassLoader()) {
            @Override protected Class<?> findClass(String name) throws ClassNotFoundException {
                if (name.equals("FakeContext"))
                    return defineClass(name, patched, 0, patched.length);
                return super.findClass(name);
            }
        };
        Object fake = Class.forName("FakeContext", true, loader)
            .getDeclaredConstructor().newInstance();
        fake.getClass().getMethod("refresh").invoke(fake);
        check("agent injection refresh calls onContext, body intact",
            RuntimeState.context == fake);
        RuntimeState.context = null;
        fake.getClass().getMethod("finishRefresh").invoke(fake);
        check("agent injection finishRefresh calls onReady",
            RuntimeState.context == fake);
        RuntimeState.context = null;
    }


    // Fake Spring-shaped objects: the agent only ever talks reflection.
    public static class FakeEnv {
        public String[] getActiveProfiles() { return new String[]{"prod"}; }
    }
    public static class FakeDef {
        private final String cls;
        FakeDef(String cls) { this.cls = cls; }
        public String getBeanClassName() { return cls; }
        public String getScope() { return "singleton"; }
    }
    public static class FakeFactory {
        public final Map<String, Object> singletonObjects = new LinkedHashMap<>();
        public String[] getBeanDefinitionNames() {
            return new String[]{"orderService", "payService"};
        }
        public Object getBeanDefinition(String name) {
            return new FakeDef(name.equals("orderService")
                ? "demo.OrderService" : "demo.NewPayService");
        }
        public String[] getDependenciesForBean(String name) {
            return name.equals("orderService") ? new String[]{"payService"} : new String[0];
        }
        public Object getParentBeanFactory() { return null; }
    }
    public static class FakeContext {
        private final FakeFactory factory = new FakeFactory();
        public Object getBeanFactory() { return factory; }
        public Object getEnvironment() { return new FakeEnv(); }
        public boolean isActive() { return true; }
    }
    public static class FakeOrderService { public String placeOrder(String i) { return i; } }

    static void agentDump() throws Exception {
        FakeContext ctx = new FakeContext();
        ctx.factory.singletonObjects.put("orderService", new FakeOrderService());
        RuntimeState.context = ctx;
        String json = RuntimeAgent.buildJson();
        check("agent dump beans/profiles/dependencies",
            json.contains("\"activeProfiles\": [\"prod\"]")
            && json.contains("\"name\": \"orderService\"")
            && json.contains("\"instantiated\": \"true\"")
            && json.contains("\"orderService\": [\"payService\"]"));
        Path outFile = Files.createTempDirectory("cg-agent-out").resolve("runtime.json");
        RuntimeState.outPath = outFile.toString();
        RuntimeState.dumped.set(false);
        RuntimeAgent.dump();
        check("agent dump writes file atomically",
            Files.exists(outFile) && Files.readString(outFile).contains("runtimeVersion"));
        // transformer: other classes untouched, context class patched
        RuntimeAgent.ContextTransformer tr = new RuntimeAgent.ContextTransformer();
        check("agent transformer ignores other classes",
            tr.transform(null, "com/example/Foo", null, null, new byte[0]) == null);
        RuntimeState.context = null;
        RuntimeState.dumped.set(false);
        String noCtx = RuntimeAgent.buildJson();
        check("agent dump without context warns honestly",
            noCtx.contains("no Spring ApplicationContext seen"));
    }

    static void cliCoverage() throws Exception {
        int[] exit = new int[1];
        Path outDir = Files.createTempDirectory("cg-cli-out");
        String out = captureOut(() -> Main.run(new String[]{
            "scan", "examples/order-service", "--out", outDir.toString()}), exit);
        check("cli scan writes graph.json/html", exit[0] == 0
            && Files.exists(outDir.resolve("graph.json"))
            && Files.exists(outDir.resolve("graph.html")) && out.contains("15 nodes"));
        out = captureOut(() -> Main.run(new String[]{
            "scan", "examples/order-service", "--format", "mermaid"}), exit);
        check("cli scan mermaid to stdout", exit[0] == 0 && out.startsWith("flowchart LR"));
        out = captureOut(() -> Main.run(new String[]{
            "scan", "examples/order-service", "--format", "mermaid",
            "--out", outDir.toString()}), exit);
        check("cli scan mermaid to file", exit[0] == 0
            && Files.exists(outDir.resolve("graph.mmd")));
        out = captureOut(() -> Main.run(new String[]{
            "scan", "examples/kotlin-order-service", "--format", "openapi",
            "--out", outDir.toString()}), exit);
        check("cli scan openapi to file", exit[0] == 0
            && Files.readString(outDir.resolve("openapi.json")).contains("/api/korders"));
        out = captureOut(() -> Main.run(new String[]{
            "impact", "examples/order-service", "orders"}), exit);
        check("cli impact", exit[0] == 0 && out.contains("POST /api/orders"));
        out = captureOut(() -> Main.run(new String[]{
            "trace", "examples/order-service", "POST /api/orders",
            "--format", "mermaid-sequence"}), exit);
        check("cli trace sequence", exit[0] == 0 && out.startsWith("sequenceDiagram"));
        String patch = "diff --git a/src/main/java/com/acme/order/service/OrderService.java "
            + "b/src/main/java/com/acme/order/service/OrderService.java\n"
            + "--- a/src/main/java/com/acme/order/service/OrderService.java\n"
            + "+++ b/src/main/java/com/acme/order/service/OrderService.java\n"
            + "@@ -24,3 +24,3 @@ public class OrderService {\n"
            + "     public String createOrder(String body) {\n"
            + "-        inventoryClient.reserve(body);\n"
            + "+        inventoryClient.reserve(body + \"!\");\n";
        String[] holder = new String[1];
        withStdin(patch, () -> {
            try {
                holder[0] = captureOut(() -> Main.run(new String[]{
                    "diff-impact", "examples/order-service", "--format", "markdown"}), exit);
            } catch (Exception e) { throw new RuntimeException(e); }
        });
        check("cli diff-impact stdin markdown", exit[0] == 0
            && holder[0].contains("POST /api/orders"));
        out = captureOut(() -> Main.run(new String[]{"check", "examples/shop-multimodule"}), exit);
        check("cli check clean exit 0", exit[0] == 0 && out.contains("0 error"));
        out = captureOut(() -> Main.run(new String[]{
            "check", "examples/order-service", "--rule", "bogus=error"}), exit);
        check("cli check invalid rule exit 2", exit[0] == 2);
        out = captureOut(() -> Main.run(new String[]{
            "check", "examples/order-service", "--format", "json"}), exit);
        check("cli check json", exit[0] == 0 && jsonBalanced(out.trim()));
        String mcpIn = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\"}\n"
            + "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}\n"
            + "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":"
            + "{\"name\":\"list_endpoints\",\"arguments\":{}}}\n"
            + "{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"tools/call\",\"params\":"
            + "{\"name\":\"impact_of_change\",\"arguments\":{\"symbol\":\"orders\"}}}\n"
            + "{\"jsonrpc\":\"2.0\",\"id\":5,\"method\":\"tools/call\",\"params\":"
            + "{\"name\":\"graph_stats\",\"arguments\":{}}}\n"
            + "not json at all\n";
        withStdin(mcpIn, () -> {
            try {
                holder[0] = captureOut(() -> Main.run(new String[]{
                    "mcp", "examples/order-service"}), exit);
            } catch (Exception e) { throw new RuntimeException(e); }
        });
        check("cli mcp protocol round-trip", exit[0] == 0
            && holder[0].contains("\"name\":\"cinnagraph\"")
            && holder[0].contains("impact_of_change")
            && holder[0].contains("POST /api/orders")
            && holder[0].contains("nodes: 15"));
    }

    static void round5() throws Exception {
        // ---- watch relevance matrix ----
        Path root = Path.of("/tmp/cg-watch-root"), out = root.resolve(".cg-out");
        check("watch relevant java", Watch.relevant(root, out,
            root.resolve("src/main/java/a/A.java"), Set.of()));
        check("watch relevant xml/yml", Watch.relevant(root, out,
            root.resolve("src/main/resources/m.xml"), Set.of())
            && Watch.relevant(root, out, root.resolve("application.yml"), Set.of()));
        check("watch ignores non-source", !Watch.relevant(root, out,
            root.resolve("README.md"), Set.of())
            && !Watch.relevant(root, out, root.resolve("graph.json"), Set.of()));
        check("watch ignores out dir", !Watch.relevant(root, out,
            out.resolve("graph.json"), Set.of())
            && !Watch.relevant(root, out, out.resolve("X.java"), Set.of()));
        check("watch ignores target/build/.git/src-test",
            !Watch.relevant(root, out, root.resolve("target/a/A.java"), Set.of())
            && !Watch.relevant(root, out, root.resolve("build/A.java"), Set.of())
            && !Watch.relevant(root, out, root.resolve(".git/A.java"), Set.of())
            && !Watch.relevant(root, out, root.resolve("src/test/java/a/ATest.java"), Set.of()));
        check("watch honours --exclude", !Watch.relevant(root, out,
            root.resolve("gen/a/A.java"), Set.of("gen"))
            && !Watch.relevant(root, out, root.resolve("a/gen/A.java"), Set.of("gen")));
        check("watch ignores outside root", !Watch.relevant(root, out,
            Path.of("/tmp/elsewhere/A.java"), Set.of()));

        // ---- watch live: initial scan, burst debounced to one rescan, then another ----
        Path proj = dirOf(Map.of("src/main/java/a/C.java",
            "package a; import org.springframework.web.bind.annotation.*;"
            + " @RestController class C { @GetMapping(\"/one\") String one() { return \"1\"; } }"));
        Path wout = proj.resolve(".cg-out");
        int[] rescans = {-1};
        Exception[] failure = {null};
        Thread t = new Thread(() -> {
            try {
                rescans[0] = Watch.watch(proj, wout, Set.of(), 200, 2,
                    new java.io.PrintStream(new java.io.ByteArrayOutputStream()));
            } catch (Exception e) { failure[0] = e; }
        });
        t.setDaemon(true);
        t.start();
        long deadline = System.currentTimeMillis() + 10000;
        while (!Files.exists(wout.resolve("graph.json")) && System.currentTimeMillis() < deadline)
            Thread.sleep(50);
        check("watch initial scan writes graph", Files.exists(wout.resolve("graph.json"))
            && Files.readString(wout.resolve("graph.json")).contains("/one")
            && Files.exists(wout.resolve("graph.html")));
        Thread.sleep(400); // watcher registered before initial scan; let it settle
        // burst of three writes inside the debounce window = one rescan
        Files.writeString(proj.resolve("src/main/java/a/C.java"),
            "package a; import org.springframework.web.bind.annotation.*;"
            + " @RestController class C { @GetMapping(\"/two\") String two() { return \"2\"; } }");
        Files.writeString(proj.resolve("src/main/java/a/D.java"),
            "package a; import org.springframework.stereotype.Service; @Service class D {}");
        Files.writeString(proj.resolve("notes.md"), "not a source file");
        deadline = System.currentTimeMillis() + 10000;
        while (!Files.readString(wout.resolve("graph.json")).contains("/two")
                && System.currentTimeMillis() < deadline) Thread.sleep(50);
        check("watch rescans on source change", Files.readString(wout.resolve("graph.json"))
            .contains("/two"));
        Thread.sleep(800);
        check("watch debounce coalesces burst", t.isAlive()); // still waiting for rescan #2
        Files.writeString(proj.resolve("src/main/java/a/C.java"),
            "package a; import org.springframework.web.bind.annotation.*;"
            + " @RestController class C { @GetMapping(\"/three\") String three() { return \"3\"; } }");
        t.join(10000);
        check("watch second rescan then stops at max-rescans", !t.isAlive()
            && failure[0] == null && rescans[0] == 2
            && Files.readString(wout.resolve("graph.json")).contains("/three"));

        // ---- cli: --watch rejects --format ----
        int[] exit = {-1};
        captureOut(() -> Main.run(new String[]{
            "scan", "examples/order-service", "--watch", "--format", "openapi"}), exit);
        check("cli watch+format exit 2", exit[0] == 2);

        // ---- distribution artifacts: static validation ----
        String action = Files.readString(Path.of("action.yml"));
        check("action.yml composite + inputs", action.contains("using: composite")
            && action.contains("diff-impact") && action.contains("scripts/action-run.sh")
            && action.contains("pull-requests: write"));
        String script = Files.readString(Path.of("scripts/action-run.sh"));
        check("action script summary/comment/check", script.contains("GITHUB_STEP_SUMMARY")
            && script.contains("gh pr comment") && script.contains("diff-impact")
            && script.contains("INPUT_CHECK"));
        String docker = Files.readString(Path.of("Dockerfile"));
        check("dockerfile multi-stage non-root jar entry", docker.contains(" AS build")
            && docker.contains("eclipse-temurin:17-jre") && docker.contains("USER cinnagraph")
            && docker.contains("ENTRYPOINT [\"java\", \"-jar\""));
        check("dockerignore excludes build output",
            Files.readString(Path.of(".dockerignore")).contains("out"));
        String dist = Files.readString(Path.of("docs/distribution.md"));
        check("distribution drafts labelled unpublished", dist.contains("still drafts")
            && dist.contains("jbang-catalog") && dist.contains("SDKMAN")
            && dist.contains("Homebrew") && dist.contains("<SHA256>"));
        check("launch drafts present and marked",
            Files.exists(Path.of("docs/launch/release-notes-v0.1.0.md"))
            && Files.exists(Path.of("docs/launch/release-notes-v0.1.0.zh-CN.md"))
            && Files.readString(Path.of("docs/launch/show-hn.md")).contains("DRAFT")
            && Files.readString(Path.of("docs/launch/juejin.md")).contains("草稿")
            && Files.readString(Path.of("docs/launch/v2ex.md")).contains("草稿"));
    }
}

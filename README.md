# Cinnagraph

![Cinnagraph](assets/banner.svg)

**Drawn in cinnabar, clear at a glance.** Before you change the code, see
how your Spring project actually runs.

Generic code graphs know classes and calls. They don't know that
`POST /api/orders` writes the `orders` table, publishes `order-created`, and
only wires up when a property is on. Cinnagraph reads Spring semantics and
draws the runtime chain:

```
endpoint -> controller -> service interface -> impl -> mapper -> table
                                                     -> feign client
                                                     -> topic -> listener
```

Zero dependencies, single jar, fully offline. It never compiles or runs your
project. JDK 17+.

> Status: 0.1.0 release candidate, being polished locally before public release.

## 30-second demo

```bash
./demo.sh   # scan -> trace -> sequence -> OpenAPI -> diff-impact -> Kotlin, on the examples
```

Or step by step:

```bash
./build.sh
java -jar cinnagraph.jar scan examples/shop-multimodule --out /tmp/cg
open /tmp/cg/graph.html            # visual graph, click a node to focus

java -jar cinnagraph.jar trace  examples/shop-multimodule "POST /api/shop/items"
java -jar cinnagraph.jar impact examples/shop-multimodule shop_items
```

`trace` prints the full chain from an endpoint to tables and topics, at
**method level**: it follows only the handler's actual call chain (including
intra-class calls), so sibling methods' table reads/writes are not expanded.
`impact` answers the reverse: if this table or class changes, which endpoints
and services are affected? `impact <project> OrderService#createOrder` narrows
to the method and lists only its real callers; append `/arity`
(`#createOrder/1`) to pick one overload.

Two more commands for the change itself:

```bash
# What does this diff touch? Paste the markdown straight into your PR.
java -jar cinnagraph.jar diff-impact . --base origin/main --format markdown
git diff | java -jar cinnagraph.jar diff-impact .          # or via stdin

# Architecture guard for CI (exit 1 on error-severity violations)
java -jar cinnagraph.jar check .
java -jar cinnagraph.jar check . --rule dependency-cycle=warn

# Mermaid for GitHub markdown (aggregated by kind when too large)
java -jar cinnagraph.jar scan . --format mermaid --focus OrderService --depth 2

# OpenAPI 3.1 skeleton from the endpoints (params captured, responses not analyzed)
java -jar cinnagraph.jar scan . --format openapi --out /tmp/api

# Trace as a Mermaid sequence diagram
java -jar cinnagraph.jar trace . "POST /api/orders" --format mermaid-sequence

# Keep the graph fresh while you edit (debounced re-scan on source change)
java -jar cinnagraph.jar scan . --out /tmp/cg --watch

# Architecture change report between two graph snapshots (CI-friendly)
java -jar cinnagraph.jar graph-diff old/graph.json new/graph.json --format markdown

# Report-only dead code: unused methods / mapper statements / beans
java -jar cinnagraph.jar dead-code . --format markdown

# Security sweep: unauthenticated write endpoints, MyBatis ${} splices,
# SQL built by concatenation, sensitive log calls, hardcoded secrets
java -jar cinnagraph.jar security-scan . --format markdown

# What everything depends on, and write chains with no @Transactional
java -jar cinnagraph.jar hotspots . --top 10 --format markdown
java -jar cinnagraph.jar tx-report . --format markdown

# What actually wires up under a profile, and dev vs prod node diff
java -jar cinnagraph.jar scan . --profile prod
java -jar cinnagraph.jar scan . --profile dev,prod
```

`diff-impact` maps changed lines to methods (`name/arity`), then reports
affected endpoints, tables, listener topics and scheduled jobs with a
deterministic risk grade (write path to a table, endpoint contract,
transactional method, config change → high). It also lists the test
classes under `src/test` that reference a changed or affected
class/method, with ready-to-run `mvn -Dtest=...` / `gradle --tests`
command lines. `check` enforces
controller-not-directly-to-mapper/repository, class dependency cycles
(SCC), and cross-module dependencies your build file actually declares
(Maven/Gradle, transitive closure).

For coding agents (MCP; Claude Code / Codex setup in the
[manual](docs/manual.md)):

```bash
java -jar cinnagraph.jar mcp /path/to/your-spring-project
# tools: impact_of_change / trace_endpoint / find_table_writers /
#        find_table_readers / list_endpoints / graph_stats
```

## How it differs from generic code graphs

| | Generic graph (tree-sitter style) | Cinnagraph |
|---|---|---|
| Languages | Many | Java / Spring only |
| Understands | Classes, symbols, call edges | Routes, injection, interface → impl, table reads/writes, topics, Feign, conditional wiring, transactions |
| Interface layer | Dead end | Connected to implementations; multiple impls warned, not hidden |
| Mappers | Plain interfaces | XML namespaces, annotation SQL, MyBatis-Plus all recognized |
| When unsure | Silent | Confidence labels + warnings; never guesses |
| Form factor | Node/Python toolchain | Single jar, offline, JDK 17+ |

## Validated on real projects (2026-12-22)

| Project | Nodes | Edges | Warnings | Spot checks |
|---|---|---|---|---|
| spring-petclinic | 41 | 79 | 0 | 16 endpoints, controllers 6/6, repositories 3/3, 6 entities → 6 tables |
| macrozheng/mall (519 main-source files) | 613 | 2119 | 1 | 47 controllers, 96 service interfaces+impls (48 `@Service` impls), 104 mappers, 76 tables, 239 endpoints; 12 random endpoints verified in source |
| Local Agent Guard (Spring Boot starter) | 9 | 18 | 0 | `@AutoConfiguration` + `@Bean` definition chain complete |
| RuoYi-Vue (297 files, classic layering) | 299 | 994 | 1 | 146 endpoints, 24 controllers, 20 mappers, 22 tables, 149 read / 81 write edges; 12 random endpoints verified in source; scan ~1.8s |
| Halo (1063 files, WebFlux functional routes) | 684 | 1973 | 67 | 191 functional endpoints (was 0), 39 events; 12 random endpoints verified; scan ~5.9s |

mall's single warning is an ambiguous same-name type (`OmsOrderDetail`) with
no import to disambiguate — the tool warns instead of wiring the wrong edge.
RuoYi exposed MyBatis `<sql>` fragments + `<include>`, now expanded (read
edges 77 → 149, warnings 49 → 1); Halo exposed WebFlux functional routes, now
extracted (endpoints 0 → 191, paths may be group-relative, marked medium).
RuoYi-Vue also exports a valid OpenAPI 3.1 skeleton: 131 paths, 146
operations, 100 parameters, 36 request bodies (JSON verified).

A dead-code sweep on RuoYi reports 43 findings out of 359 methods, 167
mapper statements and 73 beans checked — the top of the list is the
kind of thing you would expect (unused `deleteXByIds` statements,
quartz task methods only reachable by reflection), each labelled with
a confidence and the false-positive reasons. RuoYi ships no `src/test`
Java tests, so test-impact on it honestly reports none.

A security-scan on RuoYi reports 21 findings: 15 of 83 write endpoints carry no auth
annotation (68 do; login/register land at low, the rest medium because
a security config exists and URL rules may cover them), 5 `${}` splices
(the `params.dataScope` data-scope fragments), and the plaintext token
secret in `application.yml` — location only, value never printed.
tx-report finds 41 of 59 write chains without `@Transactional`, 2 of
them writing more than one table; hotspots puts `RedisCache` first
(8 callers) and `sys_user` as the table reached by most endpoints (31).
On the bundled fixture, node/edge recall and precision are 15/15 and 21/21
(`./test.sh`, 238 tests including the boundary and fuzz matrices).
The Dockerfile was built and run on 2026-12-22 (image 310 MB, ~13 s with
base images cached): `--version` prints `cinnagraph 0.1.0`, the runtime
user is uid 10001, and scanning the bundled example inside the image
gives the same 15 nodes / 27 edges. The build host was a nested sandbox
where dockerd's runc cannot `setns`, so the image was built with buildah
(chroot isolation) and exercised in its rootfs; a plain `docker build`
on a normal host uses the same Dockerfile unchanged.

## What it understands

- Routes, including `static final String` constant paths and `${...}`
  placeholders resolved from `application.yml`/`properties`
- Constructor/field injection, interface → implementation (multi-impl warned)
- MyBatis XML (namespace counts even without `@Mapper`), annotation SQL,
  MyBatis-Plus `BaseMapper`/`@TableName`
- Spring Data repositories, JPA `@Entity`/`@Table`
- `@FeignClient`, Dubbo `@DubboService`/`@DubboReference`, Kafka/Rabbit/
  Spring Cloud Stream (`@StreamListener` and functional Consumer/Supplier
  bindings) listeners and publishing, `@Scheduled`,
  `@ConditionalOnProperty`, `@Transactional`, `@Bean`, `@AutoConfiguration`
- WebFlux functional routes (builder and predicate styles, nest prefixes),
  `@Cacheable`/`@CacheEvict` cache edges, `@Async`, `@EventListener` and
  `publishEvent` event edges
- Kotlin Spring (regex-level, marked `language: kotlin`, medium
  confidence): stereotyped classes, primary-constructor injection,
  annotated handlers/services, literal routes — see
  `examples/kotlin-order-service`. `coRouter` DSL degrades to a warning.
- Multi-module repos scanned as one; `src/test`, `target`, `build` excluded,
  `--exclude <dir>` excludes more (repeatable, comma-separated)
- `graph.html` has kind filter toggles, a node detail sidebar (in/out edges)
  and PNG export, fully offline; an empty scan gets an explanation page,
  and printing drops the toolbar

## Honest limitations

- Tolerant static parsing; no compilation, no classpath. Reflection, runtime
  proxies and AOP advice chains are not resolved; dynamically built SQL is
  not followed in the graph (`security-scan` reports the splice points).
  Uncertainty is labelled `medium`/`low` with warnings.
- `trace` and `Class#method[/arity]` impact are method-level; overloads are
  distinguished by parameter count. Plain class impact stays class-level.
  Reflective calls and calls through dynamic proxies cannot be followed.
- `diff-impact` maps changed lines to methods in the current working tree;
  a pure deletion falls back to the hunk context, and changes that map to no
  method are reported as class-level rather than dropped. Untracked files
  are not in a git diff — `git add -N` them first.
- Multiple implementations are all shown; which one runs is decided by the
  injection point, and the graph won't choose for you.
- Accuracy numbers come from the three real projects above plus the fixture;
  your project may differ — that's what the warnings are for.
- `dead-code` is a report, not a verdict: reflection, SpEL strings,
  `ApplicationContext` lookups and external callers are invisible to a
  static graph, so every finding carries a confidence and the reasons
  it might be wrong. Test-impact matches references by import / FQN /
  unambiguous simple name; a test that only exercises a class through
  HTTP or reflection will not be listed.
- Profile views evaluate `@Profile` expressions and
  `@ConditionalOnProperty` against `application.yml` overlaid with
  `application-{profile}.yml`. Other conditionals
  (`@ConditionalOnClass`, `@ConditionalOnBean`, ...) are not evaluated;
  unparseable conditions stay active and are listed as unknown.

## FAQ

**How is this different from CodeGraph / GitNexus?** Those are multi-language
symbol/call graphs. Cinnagraph is Java/Spring only and reads runtime
semantics: which endpoint writes which table, which listener consumes
which topic, how interface → implementation is wired. Need every
language, use them; need to know what a Spring change touches, use this.

**How accurate is it?** On the bundled fixture, node/edge recall and
precision are 15/15 and 21/21. On four real projects (petclinic, mall,
RuoYi-Vue, Halo) spot-checked endpoints were 12/12 each time; see the
validation table above. Anything inferred is labelled `medium`/`low` with
warnings — the tool says when it is unsure instead of guessing.

**Does my code leave my machine?** No. Single jar, zero dependencies, fully
offline; it never compiles, runs, or uploads your project. `graph.html`
does contain your class/route/table names — review before sharing it.

**How fast on a large repo?** RuoYi-Vue (297 files) scans in ~1.3s, Halo
(1063 files) in ~5.9s, excluding JVM startup. Malformed input degrades to
warnings: binary/truncated files, deep nesting, cyclic MyBatis includes
and symlink loops are fuzz-tested; single files over 4MB are skipped with
a warning.

**Kotlin support?** Basic and honest about it: stereotyped classes,
constructor injection, annotated handlers and literal routes at medium
confidence. Functional `coRouter` routes, delegates and extension
functions are not extracted — you get a warning, not a guessed edge.

## Docs and development

- [Manual](docs/manual.md) · [使用手册](docs/manual.zh-CN.md) ·
  [中文 README](README.zh-CN.md)
- Distribution: GitHub Action (`action.yml`), Dockerfile, and drafted
  JBang / Homebrew / SDKMAN! channels in
  [docs/distribution.md](docs/distribution.md) (effective after the
  public release; nothing is published yet).
- Agent setup: [MCP client configs](docs/mcp-clients.md)
  (Claude Code / Cursor / VS Code / Codex) and [SKILL.md](SKILL.md)
  (when an agent should call which tool).
- `./test.sh` runs all 238 tests; `./coverage.sh` reports JaCoCo coverage
  (line 92.6%, branch 72.6% at last run); `./package.sh` builds the
  release jar + SHA256.
- See [CONTRIBUTING.md](CONTRIBUTING.md) and [SECURITY.md](SECURITY.md).

## Sister project

Cinnagraph draws the map; [cinnaseal](https://github.com/Ade-hale/cinnaseal)
stands guard — human approval and audit for dangerous agent tool calls.
One in cinnabar ink, one in cinnabar seal.

## License

MIT

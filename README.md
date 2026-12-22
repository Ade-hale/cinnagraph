# Cinnagraph

![Cinnagraph — drawn in cinnabar, clear at a glance](assets/banner.svg)

[![CI](https://github.com/Ade-hale/cinnagraph/actions/workflows/ci.yml/badge.svg)](https://github.com/Ade-hale/cinnagraph/actions/workflows/ci.yml)
[![Java 17 / 21](https://img.shields.io/badge/Java-17%20%2F%2021-b5651d)](https://github.com/Ade-hale/cinnagraph/actions/workflows/ci.yml)
[![tests](https://img.shields.io/badge/tests-273%20passing-4c7a3f)](#validated-on-real-projects-2026-12-22)
[![License: MIT](https://img.shields.io/badge/License-MIT-c8402a)](LICENSE)

[中文](README.zh-CN.md) · [Manual](docs/manual.md) · [MCP client setup](docs/mcp-clients.md)

**Drawn in cinnabar, clear at a glance.** Before you change the code, see
how your Spring project actually runs.

Generic code graphs know classes and calls. They don't know that
`POST /api/orders` writes the `orders` table, publishes `order-created`,
and only wires up when a property is on. Cinnagraph reads Spring semantics
and draws the runtime chain:

```mermaid
flowchart LR
    EP["POST /api/orders"] --> C[OrderController]
    C --> S[OrderService]
    S --> M[OrderMapper] --> T[(orders)]
    S --> F[InventoryClient<br/>Feign]
    S -->|publishes| MQ{{order-created}} --> L[OrderListener]
```

Zero dependencies, single jar, fully offline. It never compiles or runs
your project, and your code never leaves your machine. JDK 17 or newer;
CI runs on 17 and 21.

![What graph.html looks like](assets/graph-preview.svg)

<sub>Schematic of `graph.html` — ink-dark, cinnabar accents, columns by
kind, click a node to focus its neighbours, detail sidebar on the right.
Run `scan` and open the generated `graph.html` for the real thing;
fully offline, no CDN.</sub>

## Quick start

```bash
git clone https://github.com/Ade-hale/cinnagraph.git
cd cinnagraph
bash ./build.sh                     # builds cinnagraph.jar; JDK 17+ is all you need

java -jar cinnagraph.jar scan /path/to/your-spring-project --out /tmp/cg
open /tmp/cg/graph.html             # the visual graph
```

No JDK handy? Docker works (build the image locally; no registry image yet):

```bash
docker build -t cinnagraph .
docker run --rm -v "$PWD:/work" cinnagraph scan /work --out /work/.cinnagraph
docker run --rm -v "$PWD:/work" cinnagraph trace /work "POST /api/orders"
```

Or run the bundled examples first — 30 seconds, everything included:

```bash
bash ./demo.sh   # scan -> trace -> sequence -> OpenAPI -> diff-impact -> Kotlin
```

## Three minutes in

Real output from the bundled example, unedited:

```console
$ java -jar cinnagraph.jar scan examples/order-service --out /tmp/cg
scanned examples/order-service: 15 nodes, 27 edges, 0 warnings (8 files, 232 ms)
wrote /tmp/cg/graph.json and /tmp/cg/graph.html

$ java -jar cinnagraph.jar trace examples/order-service "POST /api/orders"
trace POST /api/orders
  -[handled-by: createOrder]-> controller OrderController
    -[calls: createOrder -> createOrder/1]-> service OrderService
      -[calls: createOrder -> reserve/1]-> feign InventoryClient
      -[calls: createOrder -> insertOrder/1]-> mapper OrderMapper
        -[writes: insertOrder]-> table orders
      -[calls: createOrder -> insertItem/1]-> mapper OrderMapper
        -[writes: insertItem]-> table order_items
      -[publishes: createOrder]-> topic order-created
        -[consumed-by: onOrderCreated]-> component OrderListener
          -[calls: onOrderCreated -> insertItem/1]-> mapper OrderMapper (seen)
```

`trace` works at **method level**: it follows only the handler's actual
call chain (including intra-class calls), so sibling methods' table
reads/writes are not expanded. Ask the reverse question with `impact`:

```bash
java -jar cinnagraph.jar impact . orders                    # what breaks if this table changes
java -jar cinnagraph.jar impact . OrderService#createOrder  # method-level; /1 picks an overload
```

And the change itself: `diff-impact` maps a diff to affected endpoints,
tables, topics and scheduled jobs, grades the risk, and lists the test
classes to run with ready-made `mvn -Dtest=...` lines. Markdown output
pastes straight into a PR description:

```bash
java -jar cinnagraph.jar diff-impact . --base origin/main --format markdown
git diff | java -jar cinnagraph.jar diff-impact .          # or via stdin
```

## Commands at a glance

| Command | What it does |
|---|---|
| `scan <project> [--out dir]` | `graph.json` + offline `graph.html`; `--format mermaid/openapi`, `--watch`, `--profile dev,prod` |
| `trace <project> "POST /api/orders"` | Method-level chain from endpoint to tables/topics/Feign; `--format mermaid-sequence` for a sequence diagram |
| `impact <project> <table/Class/Class#method[/arity]>` | Reverse blast radius |
| `diff-impact <project> [--base ref]` | What this diff touches, how risky, which tests to run |
| `check <project>` | Architecture guard: controller→mapper shortcuts, dependency cycles, undeclared cross-module deps; exit 1 on error severity |
| `graph-diff <old.json> <new.json>` | Architecture change report between two scans |
| `dead-code <project>` | Uncalled methods / mapper statements / beans. Report only |
| `security-scan <project>` | Unauthenticated write endpoints, `${}` and concatenated SQL, sensitive logs, hardcoded secrets (locations only) |
| `hotspots <project> [--top n]` | Most-depended-on classes, methods and tables |
| `tx-report <project>` | Write chains with no `@Transactional` anywhere |
| `mcp <project>` | stdio MCP server for coding agents |

Every project command accepts `--exclude <dir>` (repeatable,
comma-separated); report commands accept `--format markdown|json`.
Details in the [manual](docs/manual.md).

## In CI

The repo ships a GitHub Action: `diff-impact` on every PR, report in the
job summary, optional PR comment, optional `check` gate. This repo's own
CI dogfoods it.

```yaml
name: cinnagraph
on: pull_request
permissions:
  contents: read
  pull-requests: write        # only needed with comment: "true"
jobs:
  diff-impact:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v4
        with:
          fetch-depth: 0      # diff-impact needs history
      - uses: Ade-hale/cinnagraph@main
        with:
          path: .
          comment: "true"     # comment the report on the PR
          check: "true"       # also run the architecture guard
```

Inputs: `path`, `base-ref`, `comment`, `check`, `check-rules`,
`version`, `jar-path`, `java-version`, `setup-java` — see
[action.yml](action.yml).

## For coding agents (MCP)

```bash
java -jar cinnagraph.jar mcp /path/to/your-spring-project
# tools: impact_of_change / trace_endpoint / find_table_writers /
#        find_table_readers / list_endpoints / graph_stats
```

Copy-paste configs for Claude Code, Cursor, VS Code and Codex live in
[docs/mcp-clients.md](docs/mcp-clients.md); [SKILL.md](SKILL.md) tells an
agent when to call which tool.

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
| macrozheng/mall (519 main-source files) | 613 | 2119 | 1 | 47 controllers, 104 mappers, 76 tables, 239 endpoints; 12 random endpoints verified in source |
| RuoYi-Vue (297 files, classic layering) | 299 | 994 | 1 | 146 endpoints, 24 controllers, 20 mappers, 22 tables; 12/12 spot checks; scan ~1.8s |
| Halo (1063 files, WebFlux functional routes) | 684 | 1973 | 67 | 191 functional endpoints, 39 events; 12/12 spot checks; scan ~5.9s |

mall's single warning is an ambiguous same-name type (`OmsOrderDetail`)
with no import to disambiguate — the tool warns instead of wiring the
wrong edge. RuoYi exposed MyBatis `<sql>` fragments + `<include>`, now
expanded (read edges 77 → 149, warnings 49 → 1); Halo exposed WebFlux
functional routes, now extracted (endpoints 0 → 191, paths may be
group-relative, marked medium). RuoYi also exports a valid OpenAPI 3.1
skeleton: 131 paths, 146 operations, 100 parameters, 36 request bodies.

A `dead-code` sweep on RuoYi reports 43 findings out of 359 methods, 167
mapper statements and 73 beans checked, each labelled with a confidence
and false-positive reasons. `security-scan` reports 21: 15 of 83 write
endpoints carry no auth annotation, 5 `${}` splices, and a plaintext
token secret in `application.yml` (location only, value never printed).
`tx-report` finds 41 of 59 write chains without `@Transactional`, 2 of
them writing more than one table; `hotspots` puts `RedisCache` first
(8 callers) and `sys_user` as the table reached by most endpoints (31).

On the bundled fixture, node/edge recall and precision are 15/15 and
21/21. `bash ./test.sh` runs 273 tests including boundary and
malformed-input fuzz matrices; coverage is line 89.3%, branch 69.7%
(`bash ./coverage.sh`). The Dockerfile has been built and run: 310 MB
image, uid 10001, and scanning the bundled example inside it gives the
same 15 nodes / 27 edges. The build host was a nested sandbox where runc
cannot run containers, so buildah (chroot isolation) did the verifying;
a plain `docker build` on a normal host uses the same Dockerfile
unchanged.

## What it understands

- Routes, including `static final String` constant paths and `${...}`
  placeholders resolved from `application.yml`/`properties`
- Constructor/field injection, interface → implementation (multi-impl warned)
- MyBatis XML (namespace counts even without `@Mapper`), annotation SQL,
  MyBatis-Plus `BaseMapper`/`@TableName`
- Spring Data repositories, JPA `@Entity`/`@Table`
- `@FeignClient`, Dubbo `@DubboService`/`@DubboReference`,
  Kafka/Rabbit/Spring Cloud Stream listeners and publishing,
  `@Scheduled`, `@ConditionalOnProperty`, `@Transactional`, `@Bean`,
  `@AutoConfiguration`
- WebFlux functional routes (builder and predicate styles, nest prefixes),
  `@Cacheable`/`@CacheEvict` cache edges, `@Async`, `@EventListener` and
  `publishEvent` event edges
- Kotlin Spring (regex-level, marked `language: kotlin`, medium
  confidence): stereotyped classes, primary-constructor injection,
  literal routes — see `examples/kotlin-order-service`
- Multi-module repos scanned as one; `src/test`, `target`, `build` excluded

## AOP, reflection, and the optional runtime layer

Statically, `@Aspect` pointcuts become `intercepts` edges (aspect →
target class/method, advice type in the label): `execution(...)` with
package/class/method wildcards, `@annotation(...)`, `within(...)`,
`bean(...)`, named `@Pointcut` references, and `&&` / `||` / `!`
combinations. `trace` shows the aspect in the chain. Designators we do
not parse (`args`, `@within`, `call`, ...) become warnings at medium
confidence — no guessed edges. Literal reflection is followed too:
`Class.forName("...")` chains, `getMethod`/`getField` with literal
names, `newInstance`, and `Method.invoke` on a variable that came from
a literal `getMethod` all become `reflects` edges; dynamically built
class or method names become warnings.

Some facts only exist while the app runs: which implementation the
container actually picked, whether a conditional bean was created,
what the proxy really wraps. That layer is a switch, off by default.
Run the app once with the same jar as a Java agent, then merge:

```sh
java -javaagent:cinnagraph.jar=out=runtime.json -jar your-app.jar
java -jar cinnagraph.jar scan . --runtime runtime.json
```

The agent does not change application behaviour: it notes the Spring
`ApplicationContext` as refresh finishes and dumps bean name → actual
and target class, proxy kind (JDK/CGLIB), advisor → intercepted
methods, bean dependencies and active profiles. All Spring access is
by reflection; the jar still has zero dependencies. Without
`--runtime`, the graph is exactly the static one.

When both layers are on, the merge rules are fixed:

- **both** — same edge in both layers: deduped, `provenance: both`,
  confidence raised to high.
- **runtime-only** — added with `provenance: runtime` (resolved
  injections, actual intercepted methods, proxy targets).
- **static-only** — kept as-is, `provenance: static`.
- **conflict** — runtime wins. The static edge leaves the graph and is
  explained in `graph.json`'s `conflicts` list, never silently
  dropped: an implementation the container did not choose, a
  conditional bean that was never created, an injection the runtime
  resolved to a concrete class, a pointcut the advisor chain does not
  contain.

`scan` prints the four counts. A runtime file that is corrupt, from a
different version, stale (default limit 7 days,
`--runtime-max-age-hours`), or from another project is rejected with
exit 2 and no graph is written — there is no half-merged output. The
cost is real: you have to run the application once. See
`examples/aop-runtime-demo`.

## Limitations, plainly

- Tolerant static parsing; no compilation, no classpath. AOP pointcuts
  and literal reflection are followed (see above); dynamically built
  class/method names, SpEL and dynamically built SQL are not
  (`security-scan` reports the SQL splice points). Uncertainty is
  labelled `medium`/`low` with warnings.
- `trace` and `Class#method[/arity]` impact are method-level; plain class
  impact stays class-level. Reflective calls and calls through dynamic
  proxies cannot be followed.
- `diff-impact` maps changed lines against the current working tree; a
  pure deletion falls back to the hunk context, and changes that map to
  no method are reported as class-level rather than dropped. Untracked
  files are not in a git diff — `git add -N` them first.
- Multiple implementations are all shown; which one runs is decided by
  the injection point, and the static graph won't choose for you. The
  runtime layer (`--runtime`) is how you find out.
- `dead-code`, `security-scan` and `tx-report` are reports, not
  verdicts; every finding carries a confidence and the reasons it might
  be wrong.
- OpenAPI output is a skeleton: parameters captured, response schemas
  not analyzed.
- Accuracy numbers come from the real projects above plus the fixture;
  your project may differ — that's what the warnings are for.

## FAQ

**How is this different from CodeGraph / GitNexus?** Those are
multi-language symbol/call graphs. Cinnagraph is Java/Spring only and
reads runtime semantics: which endpoint writes which table, which
listener consumes which topic, how interface → implementation is wired.
Need every language, use them; need to know what a Spring change
touches, use this.

**How accurate is it?** On the bundled fixture, node/edge recall and
precision are 15/15 and 21/21. On four real projects, spot-checked
endpoints were 12/12 each time; see the table above. Anything inferred
is labelled `medium`/`low` with warnings — the tool says when it is
unsure instead of guessing.

**Does my code leave my machine?** No. Single jar, zero dependencies,
fully offline; it never compiles, runs, or uploads your project.
`graph.html` does contain your class/route/table names — review before
sharing it.

**How fast on a large repo?** RuoYi-Vue (297 files) scans in ~1.8s, Halo
(1063 files) in ~5.9s, excluding JVM startup. Malformed input degrades
to warnings: binary/truncated files, deep nesting, cyclic MyBatis
includes and symlink loops are fuzz-tested; single files over 4MB are
skipped with a warning.

**Kotlin support?** Basic and honest about it: stereotyped classes,
constructor injection, annotated handlers and literal routes at medium
confidence. Functional `coRouter` routes, delegates and extension
functions are not extracted — you get a warning, not a guessed edge.

## Docs

- [Manual](docs/manual.md) · [使用手册](docs/manual.zh-CN.md) ·
  [中文 README](README.zh-CN.md)
- [MCP client configs](docs/mcp-clients.md) · [SKILL.md](SKILL.md)
- Distribution (Action, Docker, JBang / Homebrew / SDKMAN! drafts):
  [docs/distribution.md](docs/distribution.md)
- Examples index: [examples/README.md](examples/README.md)
- Contributing and security: [CONTRIBUTING.md](CONTRIBUTING.md) ·
  [SECURITY.md](SECURITY.md) · [CHANGELOG.md](CHANGELOG.md)

## Sister project

Cinnagraph draws the map; [cinnaseal](https://github.com/Ade-hale/cinnaseal)
stands guard — human approval and audit for dangerous agent tool calls.
One in cinnabar ink, one in cinnabar seal.

## License

[MIT](LICENSE)

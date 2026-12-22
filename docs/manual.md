# Cinnagraph Manual

![Cinnagraph — drawn in cinnabar, clear at a glance](../assets/banner.svg)

[![CI](https://github.com/Ade-hale/cinnagraph/actions/workflows/ci.yml/badge.svg)](https://github.com/Ade-hale/cinnagraph/actions/workflows/ci.yml)
[![Java 17 / 21](https://img.shields.io/badge/Java-17%20%2F%2021-b5651d)](https://github.com/Ade-hale/cinnagraph/actions/workflows/ci.yml)
[![tests](https://img.shields.io/badge/tests-273%20passing-4c7a3f)](../README.md)
[![License: MIT](https://img.shields.io/badge/License-MIT-c8402a)](../LICENSE)

> Drawn in cinnabar, clear at a glance. 1.0.0, at
> [Ade-hale/cinnagraph](https://github.com/Ade-hale/cinnagraph);
> CI green on JDK 17 and 21. 中文：[manual.zh-CN.md](manual.zh-CN.md)。

- [Quick start](#quick-start) · [Three minutes in](#three-minutes-in) · [Commands](#commands)
- [Configuration](#configuration) · [CI](#ci) · [MCP](#mcp--for-coding-agents)
- [What it understands](#what-it-understands) · [Limitations](#limitations) · [FAQ](#faq)

## Quick start

JDK 17 or newer. Zero dependencies, single jar, fully offline. Your
project code is never executed.

```bash
git clone https://github.com/Ade-hale/cinnagraph.git
cd cinnagraph
bash ./build.sh            # builds cinnagraph.jar from source
java -jar cinnagraph.jar --version
```

No JDK? Docker works (build locally; no registry image yet. The image
runs as non-root uid 10001 and has been built and exercised):

```bash
docker build -t cinnagraph .
docker run --rm -v "$PWD:/work" cinnagraph scan /work --out /work/.cinnagraph
docker run --rm -v "$PWD:/work" cinnagraph trace /work "POST /api/orders"
```

## Three minutes in

Run it on the bundled example first. This is the actual output:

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

Open `/tmp/cg/graph.html` for the visual graph: ink-dark with cinnabar
accents, columns by kind, click a node to focus its neighbours, in/out
edges in the sidebar, kind filters, search, PNG export. Fully offline.

![What graph.html looks like](../assets/graph-preview.svg)

<sub>Schematic. Your own `graph.html` is the real thing.</sub>

Then three commands on your own project:

```bash
java -jar cinnagraph.jar scan . --out /tmp/cg                       # the whole graph
java -jar cinnagraph.jar impact . orders                            # who feels a table change
java -jar cinnagraph.jar diff-impact . --base origin/main --format markdown  # what this diff touches
```

## Commands

| Command | What it does |
|---|---|
| `scan` | Build the graph (json/html/mermaid/openapi), `--watch`, `--profile` |
| `trace` | Method-level chain from endpoint to tables/topics/Feign |
| `impact` | Reverse blast radius; supports `Class#method[/arity]` |
| `diff-impact` | What a diff touches, risk grade, tests to run |
| `check` | Architecture guard; exit 1 on error-severity violations |
| `graph-diff` | Architecture change report between two scans |
| `dead-code` | Uncalled methods/statements/beans. Report only |
| `security-scan` | Unauthenticated write endpoints, spliced SQL, sensitive logs, hardcoded secrets |
| `hotspots` | Most-depended-on classes, methods and tables |
| `tx-report` | Write chains with no `@Transactional` |
| `mcp` | stdio MCP server, six tools |


### scan — build the graph

```bash
java -jar cinnagraph.jar scan /path/to/project --out /tmp/graph
```

Writes `graph.json` (nodes, edges with method-level `fromMethod`/`toMethod`,
confidence, warnings, scan stats) and a self-contained `graph.html` (offline:
click a node to focus neighbours and see in/out edges in the sidebar, kind
filter toggles, search, PNG export; an empty scan shows an explanation
page instead of a blank graph, and printing drops the toolbar/sidebar). `src/test`, `target` and `build` are
excluded; `--exclude <dir>` excludes more (repeatable, comma-separated,
matches a path segment or relative prefix) on all commands.

`scan --format mermaid` prints a Mermaid flowchart for GitHub markdown
instead (with `--out <dir>` it writes `graph.mmd`). Nodes are grouped in
subgraphs by kind and edges deduplicated by kind. When the graph exceeds
`--max-nodes` (default 80) it is aggregated by kind — one node per kind,
edge counts as comments — and a `%%` comment says so; `--focus <symbol>
--depth <n>` (default depth 2) draws one symbol's neighbourhood instead.

`scan --watch` keeps the graph fresh while you edit: initial scan, then a
debounced re-scan (default 300 ms quiet, `--debounce-ms <n>`) whenever a
source file (`.java`/`.kt`/`.xml`/`.yml`/`.yaml`/`.properties`) changes,
rewriting `graph.json`/`graph.html` in `--out`. `.git`, `target`,
`build`, `src/test`, `--exclude` dirs and the output directory never
trigger a rescan. `--max-rescans <n>` stops after n rescans (for
scripts); Ctrl-C stops otherwise. `--watch` cannot combine with
`--format`.

### trace — full chain from an endpoint

```bash
java -jar cinnagraph.jar trace /path/to/project "POST /api/orders"
```

Walks handled-by → calls → implemented-by → reads/writes/publishes down to
tables, topics and Feign/Dubbo clients. **Method-scoped**: only the handler's
actual call chain is followed (including intra-class calls, shown as
`self-call`); sibling methods' table access and publishing are not expanded.
Output format is unchanged from the class-level era. Method identity is
`name/arity`, so overloads stay distinct. `--format mermaid-sequence`
renders the same chain as a Mermaid `sequenceDiagram` (participants in
encounter order, `(seen)` marks already-expanded targets).

### impact — blast radius of a change

```bash
java -jar cinnagraph.jar impact /path/to/project orders
java -jar cinnagraph.jar impact /path/to/project OrderService
```

Reverse reachability: if this table, class or topic changes, which endpoints,
services and scheduled jobs are affected?
`impact <project> OrderService#createOrder` is the method-level form: only
handlers/listeners/jobs and endpoints that (transitively) call that method.
Append `/arity` (`OrderService#createOrder/1`) to pick one overload; a
name-only query covers all overloads. Unknown methods (or arities) report
`no node matches`. Without `#method`, behaviour stays class-level.

### diff-impact — what does this change touch?

```bash
java -jar cinnagraph.jar diff-impact /path/to/project --base origin/main --format markdown
git diff | java -jar cinnagraph.jar diff-impact /path/to/project
java -jar cinnagraph.jar diff-impact /path/to/project --staged --format json
```

Reads a unified diff (`--base <ref>` compares the ref against the working
tree, `--staged` uses the index, otherwise stdin), maps changed lines to
methods (`name/arity`; mapper XML statements included), and reports affected
endpoints, tables, listener topics, scheduled jobs and services with a
deterministic risk grade:

- **high** — write path to a table, endpoint handler / mapper / repository /
  entity / Feign / Dubbo interface changed, transactional method changed,
  runtime config (`application*.yml|properties`) changed, deleted Java file,
  or a blast radius of 10+ endpoints.
- **medium** — endpoints, scheduled jobs or listeners affected, a topic
  published, or build files (`pom.xml`, `build.gradle`) changed.
- **low** — nothing reachable affected (test/docs-only changes land here).

It also does test-impact: test classes under `src/test` that reference a
changed class/method (direct), a class the change affects (indirect), or
that changed themselves are listed with the reason, plus ready-to-run
`mvn -Dtest=A,B test` and `gradle test --tests "A"` command lines.
Reference matching uses imports, fully-qualified names, and simple names
only when unambiguous in the graph; a test that reaches the class only
through HTTP or reflection will not be found.

`--format markdown` is made to paste into a PR description; `json` carries
the same data structured. Changes that map to no method are reported as
class-level, and files that are not graph nodes are listed as unmapped —
nothing is silently dropped. A pure deletion falls back to the hunk
context header. Untracked files are not in a git diff; `git add -N` first.

### check — architecture guard for CI

```bash
java -jar cinnagraph.jar check /path/to/project
java -jar cinnagraph.jar check /path/to/project --rule dependency-cycle=warn --format json
java -jar cinnagraph.jar check /path/to/project --config cinnagraph-check.properties
```

Rules (each `error` by default; set `warn` or `off` via `--rule name=...`
or a properties config file; exit code 1 when any error-severity violation
exists):

- `controller-direct-mapper` — a controller injects or calls a mapper or
  repository directly instead of going through a service.
- `dependency-cycle` — class-level dependency cycles (strongly connected
  components over injects/calls/defines/dubbo-ref/implemented-by edges).
- `cross-module` — a class depends on another module that its build file
  does not declare. Maven `pom.xml` modules and Gradle `settings.gradle`
  includes are read; declared dependencies count transitively, as the build
  tools resolve them. Skipped with a note when no module build files exist.

### graph-diff — architecture change report

```bash
java -jar cinnagraph.jar scan . --out /tmp/before        # on the base branch
java -jar cinnagraph.jar scan . --out /tmp/after         # on your branch
java -jar cinnagraph.jar graph-diff /tmp/before/graph.json /tmp/after/graph.json --format markdown
java -jar cinnagraph.jar graph-diff old.json new.json --fail-on-change   # exit 1 if anything moved
```

Compares two `graph.json` snapshots: endpoints and tables added/removed
first, then all nodes added/removed/changed (kind, label, attrs) and
edges added/removed. Markdown is meant for CI job summaries and PR
comments. Malformed input exits 2 with the JSON offset, not a stack trace.

### dead-code — report only, nothing deleted

```bash
java -jar cinnagraph.jar dead-code /path/to/project
java -jar cinnagraph.jar dead-code /path/to/project --format markdown
```

Sweeps for bean/service methods nothing calls, mapper statements with no
caller, and beans nothing injects or enters. Handlers, listeners,
scheduled jobs, `@Bean` definitions, AOP advice, exception handlers and
lifecycle/accessor boilerplate count as used or are skipped. Every
finding carries a confidence (component/config methods are never
"high" — that is where framework callbacks live) and the false-positive
reasons: reflection, SpEL strings, `ApplicationContext` lookups,
external callers. Check before deleting; the tool will not do it for you.

### security-scan / hotspots / tx-report — report-only sweeps

```bash
java -jar cinnagraph.jar security-scan /path/to/project --format markdown
java -jar cinnagraph.jar hotspots /path/to/project --top 10
java -jar cinnagraph.jar tx-report /path/to/project --format markdown
```

`security-scan` lists five things:

- Write endpoints with no auth annotation on the handler or controller
  (Spring Security, JSR-250, Shiro and Sa-Token annotations count;
  `@PermitAll` is medium, login-style paths low, and a security config
  anywhere in the repo drops bare writes from high to medium because
  URL rules may cover them).
- MyBatis `${}` splices in mapper XML and annotation SQL (value
  position high, `ORDER BY`/`GROUP BY`/`LIMIT` identifier splices
  medium; `pom.xml` properties are not SQL).
- SQL built by string concatenation in Java/Kotlin and handed to
  JdbcTemplate, Statement, `prepareStatement`, `createNativeQuery`
  and friends: inline concatenation, a variable in between,
  `String.format`, StringBuilder accumulation and Kotlin string
  templates all count. Literal/constant-only joins and `?`
  placeholders do not.
- Log calls mentioning passwords/tokens/keys (masked lines skipped).
- Hardcoded secrets in code and `application*.yml/properties`. Values
  are never printed, only `file:line` and the name; placeholders and
  dummies are skipped.

Every finding carries its false-positive reasons. Re-run on RuoYi-Vue:
still 21 findings, 0 concatenated SQL — it has none.

`hotspots` ranks classes and methods by distinct callers (entry edges
from endpoints do not count, or every controller would win) and tables
by how many endpoints reach them, method-scoped. `tx-report` walks
every endpoint/scheduled/listener chain that writes a table and lists
the ones with no `@Transactional` on any hop, multi-table chains
first; single-statement writes are atomic anyway, and programmatic
transactions (`TransactionTemplate`) are not visible to the scan.

### scan --profile — what wires up where

```bash
java -jar cinnagraph.jar scan /path/to/project --profile prod
java -jar cinnagraph.jar scan /path/to/project --profile dev,prod
```

One profile prints active/inactive/unknown nodes with the reason;
two profiles print the node diff (only-dev, only-prod, both, neither).
`@Profile` expressions (`dev`, `!prod`, `dev & !prod`, `{"dev","test"}`)
and `@ConditionalOnProperty` (`name`/`value`, `prefix`, `havingValue`,
`matchIfMissing`) are evaluated against `application.yml` overlaid with
`application-{profile}.yml`; endpoints follow their handler class.
Other conditionals are not evaluated, and anything unparseable stays
active, listed as unknown — guessing a bean away is worse than keeping it.

### mcp — for coding agents

```bash
java -jar cinnagraph.jar mcp /path/to/project
```

A stdio MCP server with six tools: `impact_of_change` (supports
`Class#method[/arity]`), `trace_endpoint` (method-scoped chain),
`find_table_writers` / `find_table_readers` (seeded only from writes/reads
edges, method-scoped), `list_endpoints` (all endpoints + handlers) and
`graph_stats` (node/edge counts by kind, warnings, files, scan time).

Copy-paste configs for Claude Code, Cursor, VS Code and Codex live in
[mcp-clients.md](mcp-clients.md); [../SKILL.md](../SKILL.md) describes when
an agent should call which tool. In short, Claude Code (`.mcp.json`):

```json
{
  "mcpServers": {
    "cinnagraph": {
      "command": "java",
      "args": ["-jar", "/path/to/cinnagraph.jar", "mcp", "/path/to/project"]
    }
  }
}
```

Codex (`~/.codex/config.toml`):

```toml
[mcp_servers.cinnagraph]
command = "java"
args = ["-jar", "/path/to/cinnagraph.jar", "mcp", "/path/to/project"]
```

## Configuration

There is no global config file. The knobs are:

- **Exclusions**: `src/test`, `target` and `build` are excluded by
  default; `--exclude <dir>` excludes more (repeatable, comma-separated,
  matches a path segment or relative prefix) on every project command.
- **check severities**: `--rule name=error|warn|off` on the command
  line, or a properties file via `--config cinnagraph-check.properties`:

  ```properties
  # cinnagraph-check.properties
  controller-direct-mapper=error
  dependency-cycle=warn
  cross-module=off
  ```

- **Profile evaluation** reads your project's own `application.yml`
  overlaid with `application-{profile}.yml`; nothing extra to set up.
  See `scan --profile` above.
- **Watch debounce**: `--debounce-ms <n>` (default 300);
  `--max-rescans <n>` exits after n re-scans.
- **Mermaid size**: `--max-nodes` (default 80), aggregated by kind
  beyond that; `--focus <symbol> --depth <n>` draws one neighbourhood.

## CI

The repo ships a GitHub Action, and this repo's own CI dogfoods it
(the action-smoke job). Add a workflow to your repo:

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

The report lands in the job summary by default. Inputs: `path`,
`base-ref` (defaults to the PR base branch), `comment`, `check`,
`check-rules` (e.g. `--rule dependency-cycle=warn`), `version`,
`jar-path` (use a local jar instead of downloading; for forks and
dogfooding), `java-version`, `setup-java`. See
[../action.yml](../action.yml).

Prefer plain jar runs? `check` exits 1 on error-severity violations and
`graph-diff --fail-on-change` exits 1 on any change; both work as gates.

## What it understands

Routes (constant-built paths and WebFlux functional routes in builder and
predicate styles with nest prefixes; paths may be group-relative, marked
medium), constructor/field injection, interface → implementation, MyBatis XML
(`<sql>` fragments + `<include>` expanded) and annotation SQL table
reads/writes, MyBatis-Plus `BaseMapper`/`@TableName`, Spring Data
repositories, JPA `@Entity`/`@Table`, `@FeignClient`, Dubbo
`@DubboService`/`@DubboReference`, Kafka/Rabbit/Spring Cloud Stream
(`@StreamListener`, functional Consumer/Function/Supplier bindings) listeners
and publishing, `@Cacheable`/`@CachePut`/`@CacheEvict` cache edges, `@Async`,
`@EventListener`/`publishEvent` event edges, `@Scheduled`,
`@ConditionalOnProperty`, `@Transactional`, `@Bean` definitions,
`@AutoConfiguration`. `${...}` placeholders in annotations are resolved from
`application.yml` / `application.properties`; unresolvable ones stay visible
with a warning.

## Kotlin

`.kt` files get regex-level recognition: stereotyped classes
(`@RestController`/`@Service`/...), primary-constructor injection,
annotated handler/service functions, literal routes, `@Select`/`@Insert`
mapper SQL. Nodes carry `language: kotlin` and medium confidence.
`coRouter` functional routes, delegates and extension functions are not
extracted — a warning says so instead of a guessed edge. See
`examples/kotlin-order-service`.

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

## Limitations

### Robustness

Malformed input degrades to warnings, never a crash or hang: binary or
truncated Java/XML/YAML, deep brace/paren nesting, cyclic or deeply
chained MyBatis `<include>`, unclosed XML statements, symlink loops
(never descended; aliases deduplicated), and single files over 4MB
(skipped with a warning). Bad CLI usage exits 2 with usage text.

### Confidence

- `high` — read directly from annotations/code.
- `medium` — inferred (entity table name from class name, unannotated field
  injection, unresolved constant in a path).
- Warnings — ambiguous same-name types, multiple implementations, unresolved
  placeholders, malformed mapper XML. The tool warns instead of guessing.

### Known limitations

- AOP pointcuts and literal reflection are followed statically (see
  above); dynamically built class/method names, SpEL, dynamic routes
  and dynamically built SQL are not (`security-scan` reports the SQL
  splice points). No guessing. Runtime proxies and the container's
  actual choices need the opt-in runtime layer.
- `trace` and method-level `impact` tell overloads apart by
  `name/arity`; overloads differing only in parameter types merge.
- Functional-route paths may be relative to a group prefix (marked
  medium); several handlers on one path can merge into one endpoint.
- OpenAPI output is a skeleton: parameters captured, response schemas
  not analyzed, ANY verb shown as GET.
- Kotlin support is regex-level: nested classes, delegates, extension
  functions and `coRouter` are not extracted.
- Single files over 4MB are skipped with a warning; multi-module
  `application.yml` files are merged for profile evaluation.
- `dead-code` / `security-scan` / `tx-report` are reports, not
  verdicts; every finding carries a confidence and false-positive
  reasons.

## Distribution

The GitHub Action (`uses: Ade-hale/cinnagraph@main`, see CI above) and
the multi-stage non-root Dockerfile work today. JBang / Homebrew /
SDKMAN! are still drafted channels — see
[distribution.md](distribution.md); real links and checksums land with
the first release.

## FAQ

**Does it compile or run my project?** No. Tolerant static parsing, no
classpath needed; broken builds scan fine.

**Multi-module projects?** Yes — scan the repo root; cross-module
interface/impl/mapper links connect as usual (see
`examples/shop-multimodule`).

**Why is a class missing from the graph?** It probably carries no Spring
annotation and is neither injected nor an implementation. Cinnagraph draws
runtime structure, not a full class inventory.

**AOP, reflection, dynamic SQL?** Not resolved, and labelled as such.

**How fast is a scan?** Measured: RuoYi-Vue, 297 files, ~1.8s; Halo, 1063
files, ~5.9s (scan time excludes JVM startup and file writing; `stats` in
`graph.json` and MCP `graph_stats` report files and milliseconds).

**Can I share graph.html?** It contains your class names, routes and table
names — review before sharing for private projects.

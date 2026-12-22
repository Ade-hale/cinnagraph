<!-- DRAFT — pending review. Do not publish until the public repository
     and release exist; verify every link and number at that point. -->

# Cinnagraph v1.0.0

**Drawn in cinnabar, clear at a glance.** Before you change the code, see
how your Spring project actually runs.

Generic code graphs know classes and calls. They don't know that
`POST /api/orders` writes the `orders` table, publishes `order-created`,
and only wires up when a property is on. Cinnagraph reads Spring
semantics and draws the runtime chain:
endpoint → controller → service interface → impl → mapper → table /
topic / Feign client.

Zero dependencies, single jar, fully offline. It never compiles or runs
your project. JDK 17+ (the projects it scans may use any Java version).

## Highlights

- `scan` — graph.json + self-contained offline graph.html (kind filters,
  node detail sidebar, PNG export); `--watch` re-scans on change
  (debounced); `--format mermaid` for GitHub markdown;
  `--format openapi` for an OpenAPI 3.1 skeleton.
- `trace <endpoint>` — method-scoped chain from handler to tables,
  topics and clients actually called; `--format mermaid-sequence`.
- `impact <symbol|table|Class#method[/arity]>` — blast radius in
  reverse, method-scoped when you name a method.
- `diff-impact` — map a git diff to affected endpoints, tables, topics
  and scheduled jobs with a deterministic risk grade; Markdown output
  pastes straight into a PR. Ships with a GitHub Action (`action.yml`)
  that posts it to the job summary and optionally as a PR comment.
- `check` — architecture guard for CI: controller-direct-mapper,
  dependency cycles (SCC), cross-module rules from your Maven/Gradle
  declarations (transitive closure). Exit 1 on error-severity violations.
- `mcp` — stdio MCP server with six tools for coding agents
  (`impact_of_change`, `trace_endpoint`, `find_table_writers`,
  `find_table_readers`, `list_endpoints`, `graph_stats`), plus
  copy-paste client configs for Claude Code / Cursor / VS Code / Codex
  and a SKILL.md describing when to call which.
- Report-only sweeps: `security-scan` (unauthenticated write endpoints,
  MyBatis `${}` splices, SQL built by concatenation, sensitive logs,
  hardcoded secrets — values never printed), `dead-code`, `hotspots`,
  `tx-report`, and `graph-diff` between two snapshots.
- Understands routes, injection, interface → implementation, MyBatis
  XML/annotation SQL, Feign, Dubbo, message listeners, scheduled jobs,
  conditional beans, transactions, WebFlux functional routes, and
  Kotlin Spring basics (regex-level, marked medium confidence).
- AOP and reflection: pointcut expressions become `intercepts` edges
  shown in `trace`; literal reflection is linked, dynamic names warn.
  Optional runtime layer (off by default): the same jar runs as a Java
  agent on your app and dumps real beans/proxies/aspects;
  `scan --runtime` merges it into the static graph — on conflict the
  runtime wins and the static edge is explained in `conflicts`, never
  silently dropped.
- Honest about uncertainty: confidence labels and warnings instead of
  guesses; malformed input degrades to warnings (fuzz-tested).

## Validated on real projects (2026-12-22)

| Project | Nodes | Edges | Warnings | Spot checks |
|---|---|---|---|---|
| spring-petclinic | 41 | 79 | 0 | 16 endpoints, controllers 6/6, repositories 3/3 |
| macrozheng/mall (519 files) | 613 | 2119 | 1 | 239 endpoints, 76 tables; 12 random endpoints verified in source |
| RuoYi-Vue (297 files) | 299 | 994 | 1 | 146 endpoints, 22 tables; 12/12 spot checks; OpenAPI export 131 paths / 146 operations |
| Halo (1063 files, WebFlux) | 684 | 1973 | 67 | 191 functional endpoints; 12/12 spot checks; scan ~5.9s |

Bundled fixture node/edge recall and precision: 15/15 and 21/21.
273 tests passing, 89.3% line coverage.
Test suite and coverage numbers: see README.

## Known limitations

Tolerant static parsing, no compilation, no classpath: pointcuts cover
the common designators, reflection follows literals and single-variable
tracking, the rest is labelled; the runtime agent only understands
Spring's ApplicationContext. Dynamically built SQL is not followed,
though `security-scan` reports the splice points. Multiple implementations are all
shown — the graph won't choose for you. Kotlin support is regex-level.
OpenAPI export is a skeleton (responses not analyzed).

## Install

Download `cinnagraph-1.0.0.jar` below (SHA-256 in the `.sha256` file),
or build from source with `bash ./build.sh`. Docker, JBang, Homebrew and
SDKMAN! channels are drafted in `docs/distribution.md` and land after
this release.

Sister project: cinnaseal — human approval and audit for dangerous
agent tool calls. One in cinnabar ink, one in cinnabar seal.

MIT licensed.

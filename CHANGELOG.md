# Changelog

## Unreleased

- AOP + reflection static layer: `@Aspect` pointcuts (`execution`,
  `@annotation`, `within`, `bean`, named `@Pointcut`, `&&`/`||`/`!`)
  become `intercepts` edges shown in `trace`; literal reflection
  (`Class.forName` chains, `getMethod`/`getField`, `newInstance`,
  tracked `Method.invoke`) becomes `reflects` edges. Unsupported
  designators and dynamic names warn at medium confidence.
- Optional runtime layer (off by default): the same jar is a Java
  agent (`-javaagent:cinnagraph.jar=out=runtime.json`) that dumps bean
  actual/target classes, proxy kinds, advisor intercepts, dependencies
  and active profiles without changing application behaviour.
  `scan --runtime runtime.json` merges it into the static graph with
  fixed rules — both/runtime-only/static-only/conflict, runtime wins
  conflicts, superseded static edges explained in `conflicts`.
  Corrupt, stale, wrong-version or other-project runtime files are
  rejected with exit 2 and no graph written. Verified end to end on a
  real Spring Boot 4.2 app (`examples/aop-runtime-demo`): CGLIB proxy,
  LogAspect intercept and the NewPayService choice all confirmed, the
  unchosen OldPayService wiring superseded with reasons.
  273 tests; coverage line 89.3%, branch 69.7%.

- `security-scan` also catches SQL built by string concatenation in
  Java/Kotlin and handed to JdbcTemplate, Statement,
  `prepareStatement`, `createNativeQuery` and friends — inline joins,
  a variable in between, `String.format`, StringBuilder accumulation,
  Kotlin string templates. Literal/constant-only joins and `?`
  placeholders are not flagged. Re-run on RuoYi-Vue: still 21 findings,
  0 concatenated SQL.
- `graph.html`: ink-and-cinnabar palette matching the banner, node/edge
  counts in the header, an explanation page when a scan finds no nodes,
  a no-match note for the filter, and print styles that drop the
  toolbar/sidebar. Still fully offline.
- `examples/README.md` indexes the three examples and what each one
  shows. Docs copy pass over both READMEs, both manuals and the launch
  drafts; numbers and facts unchanged.
  238 tests; coverage line 92.6%, branch 72.6%.
- `security-scan`: report-only sweep for write endpoints with no auth
  annotation (Spring Security / JSR-250 / Shiro / Sa-Token annotations
  recognised; login-style paths land at low, a present security config
  drops bare writes to medium), MyBatis `${}` splices in mapper XML and
  annotation SQL (value position high, ORDER BY/GROUP BY/LIMIT medium;
  pom.xml properties are not SQL and are ignored), sensitive values in
  log calls, and hardcoded secrets in code/config — location only,
  values are never printed. On RuoYi-Vue: 21 findings (15 of 83 write
  endpoints bare, 5 dataScope splices, 1 plaintext token secret).
- `hotspots [--top <n>]`: most depended-on classes and methods by
  distinct callers, tables by endpoints reaching them (method-scoped,
  so a mapper's other tables do not inflate the count).
- `tx-report`: entry chains (endpoint/scheduled/listener) that write a
  table with no `@Transactional` on any hop, multi-table chains first.
  On RuoYi-Vue: 41 of 59 write chains uncovered, 2 multi-table.
  229 tests; coverage line 92.4%, branch 72.4%.

- Test-impact in `diff-impact`: test classes under `src/test` referencing
  a changed or affected class/method are listed with reasons, plus
  ready-to-run `mvn -Dtest=...` / `gradle --tests` commands (all three
  output formats). Ambiguous simple names need an import to count.
- `graph-diff <old.json> <new.json>`: architecture change report between
  two graph snapshots — endpoints/tables first, then nodes/edges
  added/removed/changed; `--format text|markdown|json`,
  `--fail-on-change` exits 1 for CI.
- `dead-code`: report-only sweep for unused bean/service methods, mapper
  statements and unreached beans, each with confidence and
  false-positive reasons. Framework entry points (handlers, listeners,
  `@Bean`, advice, exception handlers, lifecycle/accessors) are used or
  skipped. On RuoYi-Vue: 43 findings of 359 methods / 167 statements /
  73 beans checked.
- `scan --profile <name>` / `--profile <a>,<b>`: profile view and node
  diff from `@Profile` expressions and `@ConditionalOnProperty`
  evaluated against base + profile config; unparseable conditions stay
  active as unknown.
- Scanner fixes found by the dead-code sweep: fully-qualified annotation
  names (`@org.apache.ibatis.annotations.Select`) are recognized, and
  `@Transactional(rollbackFor = Exception.class)` no longer makes a
  method look like a nested type declaration (RuoYi edges 987 -> 994).
  213 tests; coverage line 92.0%, branch 72.7%.

- Distribution readiness (nothing published yet): composite GitHub
  Action (`action.yml` + `scripts/action-run.sh`) running diff-impact
  into the job summary with optional PR comment and `check` gate;
  multi-stage non-root `Dockerfile`; drafted JBang / Homebrew /
  SDKMAN! channels in `docs/distribution.md` (+ zh-CN), effective only
  after the public repository and first release; launch drafts under
  `docs/launch/` (release notes EN/zh-CN, Show HN, 掘金, V2EX), all
  marked pending review.
- `scan --watch`: debounced re-scan on source change rewriting
  graph.json/graph.html (`--debounce-ms`, `--max-rescans`); output and
  build/test dirs never trigger. 176 tests; coverage line 92.5%,
  branch 73.0%.
- Release hardening: adversarial input fuzz matrix (binary/truncated
  Java/XML/YAML, deep nesting, huge literals, cyclic/deep MyBatis
  `<include>`, unclosed XML statements, symlink loops, oversized files)
  degrades to warnings — no crashes, no hangs. CLI misuse exits 2.
  Trace is iterative (thousands-deep call chains are safe).
- `scan --format openapi`: OpenAPI 3.1 skeleton from endpoint nodes with
  captured handler parameters (`x-handler`/`x-confidence` per operation);
  RuoYi-Vue exports 131 paths / 146 operations, JSON verified.
- `trace --format mermaid-sequence`: Mermaid sequenceDiagram of the
  method-scoped chain.
- Kotlin Spring basic recognition (regex-level, medium confidence):
  stereotyped classes, constructor injection, annotated handlers,
  literal routes; `coRouter` degrades to a warning. New
  `examples/kotlin-order-service`.
- `demo.sh` 30-second demo and `coverage.sh` (JaCoCo; line 92.8%,
  branch 72.9%); 158 tests.

- `diff-impact` command: map a git diff (`--base <ref>`, `--staged`, or
  stdin) to methods and report affected endpoints, tables, listener topics
  and scheduled jobs with a deterministic risk grade; `--format
  text|markdown|json` (markdown pastes into a PR description).
- `check` architecture guard for CI: controller-direct-mapper,
  dependency-cycle (SCC) and cross-module rules (Maven/Gradle declared
  dependencies, transitive closure), each configurable
  `error|warn|off` via `--rule` or a properties config; exit 1 on errors.
- Overloads distinguished by parameter count: method identity is
  `name/arity` on edges, in trace/impact and in diff-impact;
  `Class#method/arity` picks one overload.
- `scan --format mermaid`: GitHub-ready flowchart, aggregated by kind over
  `--max-nodes`, `--focus/--depth` neighbourhood view.
- Agent integration pack: `docs/mcp-clients.md` (+ zh-CN) copy-paste MCP
  configs for Claude Code / Cursor / VS Code / Codex, and `SKILL.md`
  describing when an agent should call which of the six tools.
- shop-multimodule example gained module poms; 118 tests.

- Method-level trace and `Class#method` impact: edges carry
  `fromMethod`/`toMethod`, trace follows only the handler's actual call chain
  (including intra-class calls), sibling methods are not expanded.
- WebFlux functional routes (builder + predicate styles, nest prefixes),
  Dubbo `@DubboService`/`@DubboReference`, Spring Cloud Stream
  `@StreamListener` and functional Consumer/Function/Supplier bindings,
  `@Cacheable`/`@CachePut`/`@CacheEvict` cache edges, `@Async`,
  `@EventListener`/`publishEvent` event edges.
- MyBatis `<sql>` fragments + `<include>` expansion; `TRUNCATE TABLE`;
  `information_schema.*` kept qualified.
- MCP tools added: `find_table_readers`, `list_endpoints`, `graph_stats`;
  `find_table_writers` now seeds only from writes edges (method-scoped).
- `graph.html`: kind filter toggles, node detail sidebar, PNG export.
- `--exclude <dir>` on all commands; scan stats (files, ms) in output,
  `graph.json` and `graph_stats`.
- Validated on RuoYi-Vue (299 nodes, 987 edges, 1 warning) and Halo
  (684 nodes, 1973 edges, 191 functional endpoints); 79 tests.

## 0.1.0 (unreleased)

First release candidate. Renamed from the working name SpringGraph to
Cinnagraph (cinnabar + graph), sister project of cinnaseal.

- `scan` / `trace` / `impact` / `mcp` commands, zero-dependency single jar (JDK 17+).
- Spring semantics: routes (incl. constant paths), injection, interface -> impl,
  MyBatis XML + annotation SQL, Feign, Kafka/Rabbit, scheduled jobs,
  conditional beans, transactional methods, `@Bean` definitions.
- Spring Data repositories, JPA `@Entity`/`@Table`, MyBatis-Plus
  `BaseMapper`/`@TableName`.
- `application.yml`/`application.properties` placeholder resolution for
  annotation values; profiles recorded.
- Self-contained offline `graph.html`, `graph.json` with confidence + warnings.
- Validated on spring-petclinic and macrozheng/mall (see README for numbers).

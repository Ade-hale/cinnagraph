---
name: cinnagraph
description: See how a Spring project actually runs before changing it — endpoint to table chains, change blast radius, table writers/readers. Use when working in a Java/Spring codebase and about to modify a service, mapper, entity, endpoint or topic, or when asked what a change affects.
---

# Cinnagraph — drawn in cinnabar, clear at a glance

Cinnagraph reads Spring semantics (routes, injection, interface → impl,
MyBatis SQL, Feign/Dubbo, listeners, scheduled jobs, conditional beans,
transactions) into a runtime graph. Prefer its tools over grepping when the
question is about runtime wiring rather than text.

Setup (MCP configs for Claude Code / Cursor / VS Code / Codex):
[docs/mcp-clients.md](docs/mcp-clients.md). The graph is scanned once at
server start — restart it after large refactors, or new classes will be
missing.

## Which tool when

| Situation | Tool | Argument |
|---|---|---|
| About to change a class, table or topic | `impact_of_change` | class name, table or topic |
| About to change one method | `impact_of_change` | `Class#method`, or `Class#method/arity` to pick an overload |
| "What does this endpoint actually do?" | `trace_endpoint` | `POST /api/orders` (substring matches) |
| "Who writes / reads this table?" | `find_table_writers` / `find_table_readers` | table name |
| Orienting in an unfamiliar service | `list_endpoints`, then `trace_endpoint` on the interesting ones | — |
| Sanity check / how big is this project | `graph_stats` | — |

## Workflow

1. **Before editing** a service, mapper, entity or handler: run
   `impact_of_change` on it (method form when you know the method). Note the
   affected endpoints and scheduled jobs — those are your regression surface.
2. **Before changing SQL or a table**: `find_table_writers` and
   `find_table_readers` separately; writers and readers fail differently.
3. **When debugging an endpoint**: `trace_endpoint` gives the method-scoped
   chain — only tables/topics this handler actually reaches, not everything
   its service class touches.
4. **After editing**: if the CLI is available,
   `java -jar cinnagraph.jar diff-impact . --base <ref> --format markdown`
   summarises the diff's blast radius and risk for the PR description —
   including the affected test classes and a ready-to-run
   `mvn -Dtest=...` line, so run those tests before pushing. Also
   `java -jar cinnagraph.jar check .` guards layering (controller → mapper),
   dependency cycles and cross-module declarations.
5. **Architecture moved?** Scan before/after and
   `graph-diff old/graph.json new/graph.json --format markdown` reports
   endpoints/tables/nodes/edges added or removed. `dead-code .` is a
   report-only sweep — treat findings as candidates, not verdicts
   (reflection/SpEL/external callers are invisible). `scan . --profile
   dev,prod` shows which beans only wire up in one environment.
6. **Security / risk pass?** `security-scan . --format markdown` lists
   unauthenticated write endpoints, `${}` SQL splices, sensitive log
   calls and hardcoded secrets (values never printed) — findings are
   candidates with false-positive reasons, verify before acting.
   `hotspots .` shows what a change would hurt most; `tx-report .`
   lists write chains with no `@Transactional`.

## Reading the results

- Results are method-scoped where a method is named; sibling methods are not
  expanded. A name-only `Class#method` covers all overloads.
- Multiple implementations are all shown; the injection point decides at
  runtime. Don't assume the first one runs.
- Reflection, AOP advice chains and dynamically built SQL are not resolved.
  If a chain looks too short, check for those before concluding.
- `no node matches` usually means the class carries no Spring annotation, is
  in `src/test`, or the server predates the class — restart the server.

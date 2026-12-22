<!-- DRAFT — pending review, do not post yet. Verify links/numbers and
     that the repo + v1.0.0 release are public before submitting. -->

Title: Show HN: Cinnagraph – see what a Spring change actually touches

URL: https://github.com/Ade-hale/cinnagraph

Text:

I kept running into the same problem reviewing Spring changes (mine and
other people's): the diff is three lines in a service, and nobody can
quickly answer "which endpoints does this affect, and which tables does
it write?" Generic code graphs give you classes and call edges, but
they don't model Spring runtime semantics — interface → implementation
wiring, MyBatis XML statements, conditional beans, message listeners,
transaction boundaries.

So I built Cinnagraph: a zero-dependency single jar (JDK 17+, fully
offline, never compiles or runs your project) that scans a Spring
codebase and draws the runtime chain:

  endpoint -> controller -> service interface -> impl -> mapper -> table
                                                       -> topic -> listener
                                                       -> feign client

Commands I actually use:

- `trace "POST /api/orders"` — method-scoped chain from the handler to
  the tables/topics/clients it really calls (sibling methods' table
  writes are not expanded).
- `impact orders` / `impact OrderService#createOrder/1` — blast radius
  in reverse, overload-aware.
- `diff-impact --base origin/main --format markdown` — what does this
  PR touch, with a deterministic risk grade. There's a GitHub Action
  that puts it in the job summary / PR comment.
- `check` — architecture guard for CI (controller-direct-mapper,
  dependency cycles, cross-module rules from your build files).
- `mcp` — stdio MCP server with six tools, so coding agents can ask
  "who writes this table?" instead of grepping and guessing.

Anything inferred gets a confidence label and a warning instead of a
silently wrong edge. Reflection and AOP advice chains are not
resolved, and it says so.

Validation so far (2026-12-22): spring-petclinic (41 nodes, 0
warnings), macrozheng/mall (613 nodes, 239 endpoints, 76 tables,
1 warning), RuoYi-Vue (299 nodes, 146 endpoints, 1 warning), Halo —
WebFlux functional routes, 684 nodes, 191 endpoints extracted, ~5.9s
scan for 1063 files. Spot-checked endpoints were 12/12 on each of the
larger three. Bundled fixture recall/precision is 15/15 nodes, 21/21
edges; the test suite and coverage numbers are in the README.

I'd especially like feedback from people running large Spring
monoliths: where does the graph lie to you, and what would make
diff-impact trustworthy enough to gate a PR on?

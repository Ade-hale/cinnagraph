# Examples

Three small projects, one per shape of codebase. Build first
(`./build.sh` in the repo root), then run the commands from the repo
root. Node/edge counts below are what `scan` prints today.

## order-service — the fixture

One module, everything in it: three endpoints, a service, a MyBatis
mapper (annotation SQL plus XML), a Feign client, a Kafka listener, a
scheduled job, a conditional cache config. 15 nodes, 27 edges,
0 warnings. The test suite checks node/edge recall and precision
against this one (15/15, 21/21), so it is also the accuracy fixture.

```bash
java -jar cinnagraph.jar scan examples/order-service --out /tmp/cg
open /tmp/cg/graph.html
java -jar cinnagraph.jar trace examples/order-service "POST /api/orders"
java -jar cinnagraph.jar impact examples/order-service orders
java -jar cinnagraph.jar impact examples/order-service "OrderService#createOrder/1"
```

`trace` walks POST → controller → service → mapper → `orders` /
`order_items`, and out to the Feign client and the `order-created`
topic. `impact orders` answers the reverse and reaches the scheduled
job too.

## shop-multimodule — Maven modules, interface + impl

Three modules (`shop-api` / `shop-service` / `shop-dao`), a service
interface with its implementation in another module, and a mapper
known only from its XML namespace. 8 nodes, 12 edges, 0 warnings.
This is the one to look at for cross-module links and the `check`
rule that reads module declarations from the poms. Its own README
has the same commands with a bit more context.

```bash
java -jar cinnagraph.jar scan examples/shop-multimodule --out /tmp/cg
java -jar cinnagraph.jar trace examples/shop-multimodule "POST /api/shop/items"
java -jar cinnagraph.jar impact examples/shop-multimodule shop_items
java -jar cinnagraph.jar check examples/shop-multimodule
```

## kotlin-order-service — Kotlin, regex-level

Three `.kt` files: a `@RestController`, a service with primary
constructor injection, a mapper with annotation SQL. 6 nodes,
10 edges, 0 warnings, nodes marked `language: kotlin` at medium
confidence. Shows what Kotlin support covers and where it stops —
`coRouter` routes, delegates and extension functions are not
extracted.

```bash
java -jar cinnagraph.jar scan examples/kotlin-order-service --out /tmp/cg
java -jar cinnagraph.jar trace examples/kotlin-order-service "POST /api/korders"
```

`trace` reaches the `korders` table through controller → service →
mapper, same as the Java fixture.

## Everything at once

`./demo.sh` in the repo root runs scan, trace, sequence diagram,
OpenAPI export, diff-impact, the Kotlin example, dead-code, a profile
view, security-scan, hotspots and tx-report across these examples in
one go.

## aop-runtime-demo — AOP + optional runtime agent

A small real Spring Boot app: an `@Aspect` around `OrderService`, and
two `PayService` implementations behind `@ConditionalOnProperty`.
Static scan shows both implementations and the `intercepts` edge;
running the app once with `-javaagent:cinnagraph.jar=out=runtime.json`
and merging with `scan --runtime runtime.json` confirms the chosen
implementation and supersedes the other with a reason. See
`aop-runtime-demo/README.md`.

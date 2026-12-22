#!/bin/sh
# 30-second demo: scan -> trace -> sequence -> openapi -> diff-impact
# on the bundled examples. No network, nothing outside /tmp is touched.
set -e
cd "$(dirname "$0")"
JAVA_HOME="${JAVA_HOME:-$HOME/workspace/tools/jdk-17.0.21.1+2}"
JAVA="$JAVA_HOME/bin/java"
[ -f cinnagraph.jar ] || bash ./build.sh
OUT="$(mktemp -d /tmp/cinnagraph-demo.XXXXXX)"

echo "== 1. scan a multi-module Spring project =="
"$JAVA" -jar cinnagraph.jar scan examples/shop-multimodule --out "$OUT"
echo "   (open $OUT/graph.html for the visual graph)"

echo
echo "== 2. trace one endpoint to its table (method level) =="
"$JAVA" -jar cinnagraph.jar trace examples/shop-multimodule "POST /api/shop/items"

echo
echo "== 3. same chain as a Mermaid sequence diagram =="
"$JAVA" -jar cinnagraph.jar trace examples/order-service "POST /api/orders" \
  --format mermaid-sequence

echo
echo "== 4. OpenAPI 3.1 skeleton from the endpoints =="
"$JAVA" -jar cinnagraph.jar scan examples/order-service --format openapi \
  | head -20
echo "   ..."

echo
echo "== 5. what does this diff touch? (paste into your PR) =="
DEMO="$OUT/order-service"
cp -r examples/order-service "$DEMO"
git -C "$DEMO" init -q
git -C "$DEMO" add -A
git -C "$DEMO" -c user.email=demo@cinnagraph -c user.name=demo commit -qm baseline
sed -i.bak 's/inventoryClient.reserve(body)/inventoryClient.reserve(body + "!")/' \
  "$DEMO/src/main/java/com/acme/order/service/OrderService.java"
rm -f "$DEMO/src/main/java/com/acme/order/service/OrderService.java.bak"
"$JAVA" -jar cinnagraph.jar diff-impact "$DEMO" --base HEAD --format markdown

echo
echo "== 6. Kotlin Spring works too (regex-level, medium confidence) =="
"$JAVA" -jar cinnagraph.jar trace examples/kotlin-order-service "POST /api/korders"

echo
echo "== 7. dead-code sweep (report only) and profile view =="
"$JAVA" -jar cinnagraph.jar dead-code examples/order-service
"$JAVA" -jar cinnagraph.jar scan examples/order-service --profile dev

echo
echo "== 8. security-scan, hotspots, tx-report (report only) =="
"$JAVA" -jar cinnagraph.jar security-scan examples/order-service
"$JAVA" -jar cinnagraph.jar hotspots examples/order-service --top 3
"$JAVA" -jar cinnagraph.jar tx-report examples/order-service

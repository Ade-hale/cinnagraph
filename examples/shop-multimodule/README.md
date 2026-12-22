# shop-multimodule example

Three modules (api / service / dao), interface + impl layering, and a mapper
known only from its XML namespace — the shape of most real Spring codebases.

```bash
java -jar cinnagraph.jar scan examples/shop-multimodule --out /tmp/shop-graph
java -jar cinnagraph.jar trace examples/shop-multimodule "POST /api/shop/items"
java -jar cinnagraph.jar impact examples/shop-multimodule shop_items
java -jar cinnagraph.jar check examples/shop-multimodule   # module deps declared in the poms
```

package dev.cinnagraph;

import java.util.*;

/** Self-contained graph.html: no CDN, no external assets, works offline.
 *  Kind filter toggles, node detail sidebar (in/out edges), PNG export.
 *  Warm ink-and-cinnabar palette to match the banner; empty graphs get
 *  an explanation instead of a blank page, and print drops the chrome. */
final class Html {
    static String render(Graph g, String title) {
        List<String> kinds = List.of("endpoint", "scheduled", "topic", "event", "controller",
            "service", "component", "config", "repository", "mapper", "feign", "dubbo",
            "cache", "bean", "entity", "table");
        Map<String, Integer> col = new HashMap<>();
        for (int i = 0; i < kinds.size(); i++) col.put(kinds.get(i), i);
        // only lay out columns that actually occur, keeping the canonical order
        List<String> present = kinds.stream()
            .filter(k -> g.nodes.values().stream().anyMatch(n -> n.kind.equals(k))).toList();
        Map<String, Integer> colIdx = new HashMap<>();
        for (int i = 0; i < present.size(); i++) colIdx.put(present.get(i), i);
        Map<String, int[]> pos = new HashMap<>();
        Map<Integer, Integer> rows = new HashMap<>();
        int colW = 210, rowH = 64;
        List<Node> sorted = g.nodes.values().stream()
            .sorted(Comparator.comparingInt((Node n) -> col.getOrDefault(n.kind, 5))
                .thenComparing(n -> n.label)).toList();
        for (Node n : sorted) {
            int c = colIdx.getOrDefault(n.kind, 0);
            int r = rows.merge(c, 1, Integer::sum) - 1;
            pos.put(n.id, new int[]{30 + c * colW, 90 + r * rowH});
        }
        int width = 60 + Math.max(1, present.size()) * colW;
        int height = 140 + rows.values().stream().mapToInt(Integer::intValue).max().orElse(1) * rowH;
        // ink, paper and cinnabar, with muted neighbours so kinds stay apart
        Map<String, String> colors = Map.ofEntries(
            Map.entry("endpoint", "#c8402a"), Map.entry("scheduled", "#e0a458"),
            Map.entry("topic", "#b84a6e"), Map.entry("event", "#d4838f"),
            Map.entry("controller", "#d97742"), Map.entry("service", "#8a9a5b"),
            Map.entry("component", "#a89f91"), Map.entry("config", "#c9a227"),
            Map.entry("repository", "#5f8a7d"), Map.entry("mapper", "#c96f2e"),
            Map.entry("feign", "#8e6ba8"), Map.entry("dubbo", "#a583c4"),
            Map.entry("cache", "#d4b13c"), Map.entry("bean", "#9ab87c"),
            Map.entry("entity", "#6fa287"), Map.entry("table", "#b5651d"));
        StringBuilder b = new StringBuilder();
        b.append("<!DOCTYPE html><html lang=\"en\"><head><meta charset=\"utf-8\">")
         .append("<title>").append(esc(title)).append(" — Cinnagraph</title><style>")
                  .append("body{font-family:ui-sans-serif,system-ui,sans-serif;margin:0;background:#171310;color:#f3e9dd}")
         .append("header{padding:16px 24px;display:flex;gap:16px;align-items:center;flex-wrap:wrap;border-bottom:1px solid #453830}")
         .append("h1{font-size:18px;margin:0}.seal{display:inline-block;background:#c8402a;color:#fdf6ec;")
         .append("border-radius:4px;padding:2px 7px;margin-right:10px;font-size:13px;letter-spacing:2px;vertical-align:2px}")
         .append(".counts{color:#b8a894;font-size:12px}")
         .append("input[type=text]{padding:6px 10px;border-radius:6px;border:1px solid #453830;background:#241d18;color:#f3e9dd}")
         .append("button{padding:6px 12px;border-radius:6px;border:1px solid #453830;background:#241d18;color:#f3e9dd;cursor:pointer}")
         .append("button:hover{border-color:#c8402a;color:#e8a08d}")
         .append("button:focus-visible,input:focus-visible{outline:2px solid #c8402a;outline-offset:1px}")
         .append(".legend label{margin-right:10px;font-size:12px;cursor:pointer}.dot{display:inline-block;width:10px;height:10px;border-radius:50%;margin-right:4px}")
         .append("svg{display:block}text{fill:#f3e9dd;font-size:12px}.kind{fill:#b8a894;font-size:10px}")
         .append(".edge{stroke:#6b5a4a;fill:none;stroke-width:1.4}.elabel{fill:#b8a894;font-size:10px}")
         .append(".dim{opacity:.12}.node{cursor:pointer}.hidden{display:none}")
         .append("#sidebar{position:fixed;top:0;right:0;width:340px;max-height:100vh;overflow:auto;background:#1f1813;")
         .append("border-left:1px solid #453830;padding:16px;box-sizing:border-box;font-size:13px}")
         .append("#sidebar h2{font-size:15px;margin:0 24px 4px 0;word-break:break-all}")
         .append("#sidebar h3{font-size:12px;color:#b8a894;margin:14px 0 4px;text-transform:uppercase}")
         .append("#sidebar ul{margin:0;padding-left:16px}#sidebar li{margin:2px 0;word-break:break-all}")
         .append("#close{position:absolute;top:10px;right:10px}")
         .append(".empty-state{max-width:560px;margin:64px auto;padding:28px;border:1px dashed #6b5a4a;border-radius:10px;color:#e6d9c8}")
         .append(".empty-state h2{margin:0 0 10px;font-size:16px}.empty-state p{line-height:1.6;margin:6px 0}")
         .append(".empty-state code{background:#241d18;padding:1px 5px;border-radius:4px}")
         .append("#noresults{padding:20px 24px;color:#b8a894}")
         .append("@media print{header,#sidebar{display:none}body{background:#fff}")
         .append("svg{max-width:100%;height:auto}.bg{fill:#fff}.box{fill:#fff}")
         .append("text{fill:#222}.kind,.elabel{fill:#555}.edge{stroke:#999}}")
         .append("</style></head><body><header>")
.append("<h1><span class=\"seal\">朱砂</span>").append(esc(title)).append("</h1>")
         .append("<span class=\"counts\">").append(g.nodes.size()).append(" nodes · ")
         .append(g.edges.size()).append(" edges")
         .append(g.warnings.isEmpty() ? "" : " · " + g.warnings.size() + " warnings")
         .append("</span>")
         .append("<input type=\"text\" id=\"q\" placeholder=\"filter nodes…\" oninput=\"filter(this.value)\">")
         .append("<button onclick=\"exportPng()\">Export PNG</button>")
         .append("<button onclick=\"resetView()\">Reset</button>")
         .append("<div class=\"legend\">");
        for (String k : present)
            b.append("<label><input type=\"checkbox\" class=\"kindToggle\" value=\"").append(k)
             .append("\" checked onchange=\"toggleKinds()\"><i class=\"dot\" style=\"background:")
             .append(colors.getOrDefault(k, "#a89f91")).append("\"></i>").append(k).append("</label>");
        b.append("</div></header>");
        if (g.nodes.isEmpty()) {
            b.append("<div class=\"empty-state\"><h2>No Spring nodes found</h2>")
             .append("<p>The scan finished but recognised nothing to draw. ")
             .append("Check the path points at the project root, and that the code ")
             .append("carries Spring annotations (<code>@RestController</code>, ")
             .append("<code>@Service</code>, <code>@Mapper</code> …) — plain classes ")
             .append("with no annotation and no injection are not drawn.</p>")
             .append("<p>Warnings, if any, are in <code>graph.json</code>.</p></div>")
             .append("</body></html>");
            return b.toString();
        }
        b.append("<div id=\"noresults\" class=\"hidden\">No nodes match the filter.</div>")
         .append("<div id=\"sidebar\" class=\"hidden\"><button id=\"close\" onclick=\"closeSidebar()\">×</button>")
         .append("<div id=\"detail\"></div></div>")
         .append("<svg id=\"graph\" xmlns=\"http://www.w3.org/2000/svg\" width=\"").append(width)
         .append("\" height=\"").append(height).append("\">")
         .append("<rect x=\"0\" y=\"0\" width=\"").append(width).append("\" height=\"").append(height)
         .append("\" class=\"bg\" fill=\"#171310\"/>");
        for (Edge e : g.edges.values()) {
            int[] a = pos.get(e.from), c = pos.get(e.to);
            if (a == null || c == null) continue;
            int x1 = a[0] + 180, y1 = a[1] + 22, x2 = c[0], y2 = c[1] + 22;
            if (x2 <= x1) { x1 = a[0]; x2 = c[0] + 180; }
            int mx = (x1 + x2) / 2;
            b.append("<path class=\"edge\" stroke=\"#6b5a4a\" fill=\"none\" stroke-width=\"1.4\" data-a=\"")
             .append(esc(e.from)).append("\" data-b=\"").append(esc(e.to))
             .append("\" d=\"M").append(x1).append(' ').append(y1).append(" C").append(mx).append(' ').append(y1)
             .append(", ").append(mx).append(' ').append(y2).append(", ").append(x2).append(' ').append(y2).append("\"/>")
             .append("<text class=\"elabel\" fill=\"#b8a894\" font-size=\"10\" x=\"").append(mx)
             .append("\" y=\"").append((y1 + y2) / 2 - 3)
             .append("\" text-anchor=\"middle\">").append(esc(e.kind)).append("</text>");
        }
        for (Node n : sorted) {
            int[] p = pos.get(n.id);
            String color = colors.getOrDefault(n.kind, "#a89f91");
            b.append("<g class=\"node\" data-id=\"").append(esc(n.id)).append("\" data-kind=\"")
             .append(esc(n.kind)).append("\" onclick=\"focusNode(this)\">")
             .append("<rect x=\"").append(p[0]).append("\" y=\"").append(p[1])
             .append("\" class=\"box\" width=\"180\" height=\"44\" rx=\"8\" fill=\"#241d18\" stroke=\"").append(color).append("\"/>")
             .append("<text fill=\"#f3e9dd\" font-size=\"12\" x=\"").append(p[0] + 10)
             .append("\" y=\"").append(p[1] + 19).append("\">")
             .append(esc(trunc(n.label, 26))).append("</text>")
             .append("<text class=\"kind\" fill=\"#b8a894\" font-size=\"10\" x=\"").append(p[0] + 10)
             .append("\" y=\"").append(p[1] + 35).append("\">").append(n.kind);
            if (!n.attrs.isEmpty()) b.append(" · ").append(esc(trunc(String.join(" ", n.attrs.keySet()), 30)));
            b.append("</text><title>").append(esc(n.id)).append(' ').append(esc(n.attrs.toString())).append("</title></g>");
        }
        b.append("</svg><script>const DATA=").append(dataJson(g)).append(";")
         .append("function focusNode(el){const id=el.dataset.id;const keep=new Set([id]);")
         .append("document.querySelectorAll('.edge').forEach(e=>{if(e.dataset.a===id||e.dataset.b===id){keep.add(e.dataset.a);keep.add(e.dataset.b);e.classList.remove('dim')}else e.classList.add('dim')});")
         .append("document.querySelectorAll('.node').forEach(n=>n.classList.toggle('dim',!keep.has(n.dataset.id)));")
         .append("showDetail(id)}")
         .append("function escHtml(s){return s.replace(/&/g,'&amp;').replace(/</g,'&lt;').replace(/>/g,'&gt;')}")
         .append("function showDetail(id){const n=DATA.nodes[id];if(!n)return;let h='<h2>'+escHtml(n.label)+'</h2>';")
         .append("h+='<div>'+escHtml(n.kind)+' · '+escHtml(id)+'</div>';")
         .append("const attrs=Object.entries(n.attrs);if(attrs.length){h+='<h3>attrs</h3><ul>';")
         .append("attrs.forEach(([k,v])=>h+='<li>'+escHtml(k)+': '+escHtml(v)+'</li>');h+='</ul>'}")
         .append("const out=DATA.edges.filter(e=>e.from===id),inn=DATA.edges.filter(e=>e.to===id);")
         .append("h+='<h3>outgoing ('+out.length+')</h3><ul>';")
         .append("out.forEach(e=>h+='<li>'+escHtml(e.kind)+': '+escHtml(e.label)+' → '+escHtml(e.to)+'</li>');h+='</ul>';")
         .append("h+='<h3>incoming ('+inn.length+')</h3><ul>';")
         .append("inn.forEach(e=>h+='<li>'+escHtml(e.from)+' → '+escHtml(e.kind)+': '+escHtml(e.label)+'</li>');h+='</ul>';")
         .append("document.getElementById('detail').innerHTML=h;")
         .append("document.getElementById('sidebar').classList.remove('hidden')}")
         .append("function closeSidebar(){document.getElementById('sidebar').classList.add('hidden')}")
         .append("function filter(q){q=q.toLowerCase();let shown=0;document.querySelectorAll('.node').forEach(n=>{const hit=!q||n.dataset.id.toLowerCase().includes(q);n.classList.toggle('dim',!hit);if(hit)shown++});")
         .append("document.getElementById('noresults').classList.toggle('hidden',shown>0)}")
         .append("function toggleKinds(){const on=new Set([...document.querySelectorAll('.kindToggle:checked')].map(c=>c.value));")
         .append("const visible=new Set();document.querySelectorAll('.node').forEach(n=>{const v=on.has(n.dataset.kind);n.classList.toggle('hidden',!v);if(v)visible.add(n.dataset.id)});")
         .append("document.querySelectorAll('.edge').forEach(e=>e.classList.toggle('hidden',!(visible.has(e.dataset.a)&&visible.has(e.dataset.b))))}")
         .append("function resetView(){document.querySelectorAll('.dim').forEach(e=>e.classList.remove('dim'));")
         .append("document.querySelectorAll('.kindToggle').forEach(c=>c.checked=true);toggleKinds();closeSidebar();")
         .append("document.getElementById('q').value=''}")
         .append("function exportPng(){const svg=document.getElementById('graph');")
         .append("const xml=new XMLSerializer().serializeToString(svg);")
         .append("const img=new Image();const url=URL.createObjectURL(new Blob([xml],{type:'image/svg+xml;charset=utf-8'}));")
         .append("img.onload=function(){const scale=2;const canvas=document.createElement('canvas');")
         .append("canvas.width=svg.getAttribute('width')*scale;canvas.height=svg.getAttribute('height')*scale;")
         .append("const ctx=canvas.getContext('2d');ctx.fillStyle='#171310';")
         .append("ctx.fillRect(0,0,canvas.width,canvas.height);ctx.scale(scale,scale);ctx.drawImage(img,0,0);")
         .append("URL.revokeObjectURL(url);const a=document.createElement('a');")
         .append("a.download='cinnagraph.png';a.href=canvas.toDataURL('image/png');a.click()};img.src=url}")
         .append("</script></body></html>");
        return b.toString();
    }

    static String dataJson(Graph g) {
        StringBuilder b = new StringBuilder("{\"nodes\":{");
        int i = 0;
        for (Node n : g.nodes.values()) {
            if (i++ > 0) b.append(',');
            b.append('"').append(Json.esc(n.id)).append("\":{\"kind\":\"").append(Json.esc(n.kind))
             .append("\",\"label\":\"").append(Json.esc(n.label)).append("\",\"attrs\":{");
            int j = 0;
            for (var e : n.attrs.entrySet()) {
                if (j++ > 0) b.append(',');
                b.append('"').append(Json.esc(e.getKey())).append("\":\"")
                 .append(Json.esc(e.getValue())).append('"');
            }
            b.append("}}");
        }
        b.append("},\"edges\":[");
        i = 0;
        for (Edge e : g.edges.values()) {
            if (i++ > 0) b.append(',');
            b.append("{\"from\":\"").append(Json.esc(e.from)).append("\",\"to\":\"")
             .append(Json.esc(e.to)).append("\",\"kind\":\"").append(Json.esc(e.kind))
             .append("\",\"label\":\"").append(Json.esc(e.label)).append("\"}");
        }
        return b.append("]}").toString();
    }

    static String trunc(String s, int n) { return s.length() <= n ? s : s.substring(0, n - 1) + "…"; }
    static String esc(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}

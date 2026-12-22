# Cinnagraph 使用手册

![Cinnagraph — 朱砂绘图，一图看清](../assets/banner.svg)

[![CI](https://github.com/Ade-hale/cinnagraph/actions/workflows/ci.yml/badge.svg)](https://github.com/Ade-hale/cinnagraph/actions/workflows/ci.yml)
[![Java 17 / 21](https://img.shields.io/badge/Java-17%20%2F%2021-b5651d)](https://github.com/Ade-hale/cinnagraph/actions/workflows/ci.yml)
[![tests](https://img.shields.io/badge/tests-273%20passing-4c7a3f)](../README.zh-CN.md)
[![License: MIT](https://img.shields.io/badge/License-MIT-c8402a)](../LICENSE)

> 朱砂绘图，一图看清。0.1.0，仓库 [Ade-hale/cinnagraph](https://github.com/Ade-hale/cinnagraph)，
> CI 在 JDK 17 / 21 上全绿。English: [manual.md](manual.md)。

- [快速开始](#快速开始) · [三分钟上手](#三分钟上手) · [命令详解](#命令详解)
- [配置](#配置) · [CI 接入](#ci-接入) · [MCP 接入](#mcp--给编码-agent-用)
- [能看懂什么](#能看懂什么) · [残余与限制](#残余与限制) · [FAQ](#faq)

## 快速开始

需要 JDK 17 或更高。零依赖、单 jar、完全离线，不执行被扫描项目的代码。

```bash
git clone https://github.com/Ade-hale/cinnagraph.git
cd cinnagraph
bash ./build.sh            # 从源码构建 cinnagraph.jar
java -jar cinnagraph.jar --version
```

没有 JDK 就用 Docker（本地构建，尚无镜像仓库版本；镜像非 root 运行，
uid 10001，已实构建实跑）：

```bash
docker build -t cinnagraph .
docker run --rm -v "$PWD:/work" cinnagraph scan /work --out /work/.cinnagraph
docker run --rm -v "$PWD:/work" cinnagraph trace /work "POST /api/orders"
```

## 三分钟上手

先在自带示例上跑一遍，输出就是下面这样：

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

打开 `/tmp/cg/graph.html` 是可视化图谱：墨底朱砂、按类型分列、
点节点聚焦邻居、右侧看入/出边详情，可按类型筛选、搜索、导出 PNG，
全离线。

![graph.html 效果示意](../assets/graph-preview.svg)

<sub>示意图。实物以你扫出来的 `graph.html` 为准。</sub>

然后对自己的项目来三下：

```bash
java -jar cinnagraph.jar scan . --out /tmp/cg                       # 全图
java -jar cinnagraph.jar impact . orders                            # 改这张表谁受影响
java -jar cinnagraph.jar diff-impact . --base origin/main --format markdown  # 这次改动碰了什么
```

## 命令详解

| 命令 | 干什么 |
|---|---|
| `scan` | 生成图谱（json/html/mermaid/openapi）、`--watch`、`--profile` |
| `trace` | 接口到表/Topic/Feign 的方法级全链路 |
| `impact` | 反向影响面，支持 `Class#method[/arity]` |
| `diff-impact` | diff 碰了什么、风险分级、该跑的测试 |
| `check` | 架构守卫，error 级违规退出码 1 |
| `graph-diff` | 两次扫描的架构变更报告 |
| `dead-code` | 没人调用的方法/语句/Bean，只报告 |
| `security-scan` | 无鉴权写接口、拼 SQL、敏感日志、硬编码密钥 |
| `hotspots` | 被依赖最多的类/方法/表 |
| `tx-report` | 写表但无 `@Transactional` 的入口链 |
| `mcp` | stdio MCP 服务，六个工具 |


### scan —— 生成图谱

```bash
java -jar cinnagraph.jar scan /path/to/project --out /tmp/graph
```

输出 `graph.json`（节点、边含 `fromMethod`/`toMethod` 方法级字段、置信度、
warnings、扫描统计）和自包含的 `graph.html`（离线打开：点击节点聚焦邻居
并在侧栏看入/出边详情，可按类型筛选开关、搜索过滤、导出 PNG；一个节点
都没扫到时显示说明页，打印时去掉工具栏和侧栏）。
默认输出到项目根目录。`src/test`、`target`、`build` 目录自动排除；
`--exclude <目录>` 可再排除自定义目录（可重复，也可逗号分隔，匹配路径段
或相对路径前缀），全部命令都支持。

`scan --format mermaid` 改为输出可贴进 GitHub markdown 的 Mermaid 流程图
（带 `--out <目录>` 时写 `graph.mmd`）。节点按类型分子图、边按类型去重；
节点数超过 `--max-nodes`（默认 80）时按类型聚合（一类一节点、边数写注释）
并用 `%%` 注释注明；`--focus <符号> --depth <n>`（默认深度 2）只画某个
符号的邻域。

`scan --format openapi` 改为输出 OpenAPI 3.1 骨架（带 `--out <目录>` 时
写 `openapi.json`）：路径与动词来自接口节点，参数来自 handler 签名
（`@PathVariable`/`@RequestParam`/`@RequestHeader`/`@RequestBody` 的
名字/类型/必填），路径模板变量保证声明。只是骨架——响应 schema 不
分析，DTO 请求体是带 `x-java-type` 的 `object`，每个操作带
`x-handler` 与 `x-confidence`。

`scan --watch` 边改边看：先扫一遍，之后源码文件
（`.java`/`.kt`/`.xml`/`.yml`/`.yaml`/`.properties`）一变就防抖重扫
（默认静默 300ms，`--debounce-ms <n>` 可调），重写 `--out` 里的
`graph.json`/`graph.html`。`.git`、`target`、`build`、`src/test`、
`--exclude` 目录和输出目录本身不会触发重扫。`--max-rescans <n>`
重扫 n 次后退出（给脚本用），否则 Ctrl-C 停。`--watch` 不能与
`--format` 同用。

### trace —— 接口全链路

```bash
java -jar cinnagraph.jar trace /path/to/project "POST /api/orders"
```

从接口出发，沿 handled-by → calls → implemented-by →
reads/writes/publishes 展开到表、Topic、Feign/Dubbo 客户端。
**方法级**：只跟 handler 实际调用链走（含类内自调用，输出标
`self-call`），兄弟方法的表读写、消息发布不会被展开；输出格式与
类级时代一致。方法身份是 `name/arity`，重载按参数个数区分。
`--format mermaid-sequence` 把同一条链输出为 Mermaid `sequenceDiagram`
（参与者按出现顺序，已展开目标标 `(seen)`）。

### impact —— 变更影响面

```bash
java -jar cinnagraph.jar impact /path/to/project orders
java -jar cinnagraph.jar impact /path/to/project OrderService
```

反向回答：这张表、这个类、这个 Topic 改了，哪些接口、服务、定时任务受影响。
`impact <项目> OrderService#createOrder` 是方法级版：只列真正（传递地）
调用该方法的 handler/监听器/定时任务与接口；加 `/参数个数`
（`OrderService#createOrder/1`）选定某个重载，只写方法名则覆盖全部
重载；方法或参数个数不存在时报 `no node matches`。不带 `#方法` 时
保持类级行为。

### diff-impact —— 这次改动碰了什么

```bash
java -jar cinnagraph.jar diff-impact /path/to/project --base origin/main --format markdown
git diff | java -jar cinnagraph.jar diff-impact /path/to/project
java -jar cinnagraph.jar diff-impact /path/to/project --staged --format json
```

读统一 diff（`--base <ref>` 拿 ref 与工作区比，`--staged` 用暂存区，
否则读 stdin），把改动行映射到方法（`name/arity`，含 Mapper XML 的
statement），报受影响接口、表、监听 Topic、定时任务、服务，并给出
确定性风险分级：

- **high**——写表路径、接口 handler / Mapper / Repository / 实体 /
  Feign / Dubbo 接口变更、事务方法变更、运行时配置
  （`application*.yml|properties`）变更、删除 Java 文件、或影响面
  达 10 个接口以上。
- **medium**——有接口/定时任务/监听受影响、发布 Topic、或构建文件
  （`pom.xml`、`build.gradle`）变更。
- **low**——没有可达影响（只改测试/文档落在这里）。

还会做 test-impact：`src/test` 里引用了改动类/方法（直接）、受影响类
（间接）的测试类会被列出来并写明原因，改动过的测试文件本身也算，
附可直接跑的 `mvn -Dtest=A,B test` 与 `gradle test --tests "A"` 命令。
引用匹配认 import、全限定名，以及图里不重名的简单名；只通过 HTTP 或
反射碰到这个类的测试找不出来。

`--format markdown` 直接贴 PR 描述；`json` 是同数据的结构化版。
映射不到方法的改动按类级报，不是图节点的文件列为 unmapped，
不静默丢弃。纯删除靠 hunk 上下文兜底。未跟踪文件不在 git diff 里，
先 `git add -N`。

### check —— 架构守卫进 CI

```bash
java -jar cinnagraph.jar check /path/to/project
java -jar cinnagraph.jar check /path/to/project --rule dependency-cycle=warn --format json
java -jar cinnagraph.jar check /path/to/project --config cinnagraph-check.properties
```

三条规则（默认都是 `error`；用 `--rule 名称=warn|off` 或 properties
配置文件调整；有 error 级违规时退出码 1）：

- `controller-direct-mapper`——Controller 直接注入/调用 Mapper 或
  Repository，绕过服务层。
- `dependency-cycle`——类级循环依赖（injects/calls/defines/dubbo-ref/
  implemented-by 边上的强连通分量）。
- `cross-module`——类依赖了构建文件没声明的模块。读 Maven `pom.xml`
  模块与 Gradle `settings.gradle` include；声明的依赖按传递闭包算
  （与构建工具解析一致）。没有模块构建文件时跳过并注明。

### graph-diff —— 架构变更报告

```bash
java -jar cinnagraph.jar scan . --out /tmp/before        # 在基准分支
java -jar cinnagraph.jar scan . --out /tmp/after         # 在你的分支
java -jar cinnagraph.jar graph-diff /tmp/before/graph.json /tmp/after/graph.json --format markdown
java -jar cinnagraph.jar graph-diff old.json new.json --fail-on-change   # 有变化退出码 1
```

对比两个 `graph.json` 快照：先报接口和表的新增/删除，再报全部节点的
新增/删除/变更（kind、label、attrs）和边的新增/删除。Markdown 就是给
CI summary 和 PR 评论准备的。输入不是合法 JSON 时退出码 2 并指出偏移，
不甩堆栈。

### dead-code —— 只报告，不删

```bash
java -jar cinnagraph.jar dead-code /path/to/project
java -jar cinnagraph.jar dead-code /path/to/project --format markdown
```

扫没人调用的 Bean/Service 方法、没人用的 Mapper 语句、没人注入也
没人进的 Bean。handler、监听器、定时任务、`@Bean` 定义、AOP advice、
异常处理、生命周期和 getter/setter 都算在用或直接跳过。每条发现都标
置信度（component/config 的方法永远不标 high，那里全是框架回调）和
误报原因：反射、SpEL 字符串、`ApplicationContext` 查找、仓外调用方。
删之前自己确认，工具不会替你删。

### security-scan / hotspots / tx-report —— 只报告的三个扫查

```bash
java -jar cinnagraph.jar security-scan /path/to/project --format markdown
java -jar cinnagraph.jar hotspots /path/to/project --top 10
java -jar cinnagraph.jar tx-report /path/to/project --format markdown
```

`security-scan` 列五类东西：

- 写接口没鉴权注解（handler 和 Controller 上都没有；Spring Security、
  JSR-250、Shiro、Sa-Token 的注解都认。`@PermitAll` 落 medium，login
  这类路径落 low，仓里有安全配置时裸写接口从 high 降到 medium，因为
  URL 规则可能已经覆盖）。
- Mapper XML 和注解 SQL 里的 MyBatis `${}` 拼接（值位置 high，
  `ORDER BY`/`GROUP BY`/`LIMIT` 的标识符拼接 medium；`pom.xml` 的
  属性不是 SQL，不报）。
- Java/Kotlin 里字符串拼 SQL 再交给 JdbcTemplate、Statement、
  `prepareStatement`、`createNativeQuery` 这类入口：内联拼接、变量
  中转、`String.format`、StringBuilder 累加、Kotlin 字符串模板都认。
  只拼字面量和常量的不报，`?` 占位参数不报。
- 日志里提到密码/token/密钥的调用（已脱敏的跳过）。
- 代码和 `application*.yml/properties` 里的硬编码密钥。值绝不回显，
  只报 `文件:行` 和名字；占位符和假值跳过。

每条发现都带误报原因。RuoYi-Vue 复跑：21 条不变，字符串拼 SQL 为 0，
它没有这种写法。

`hotspots` 按不同调用方数量排类和方法（接口进 Controller 的边不算，
不然 Controller 永远第一），表按够到它的接口数排，方法级计算。
`tx-report` 走每条写表的入口链（接口/定时/监听），列出整条链没有
`@Transactional` 的，多表链排前面；单语句写本身原子，编程式事务
（`TransactionTemplate`）扫不到，报告里写明了。

### scan --profile —— 哪个环境装配了什么

```bash
java -jar cinnagraph.jar scan /path/to/project --profile prod
java -jar cinnagraph.jar scan /path/to/project --profile dev,prod
```

给一个 profile 报 active/inactive/unknown 及原因；给两个报节点差异
（只在 dev、只在 prod、都在、都不在）。`@Profile` 表达式（`dev`、
`!prod`、`dev & !prod`、`{"dev","test"}`）和 `@ConditionalOnProperty`
（`name`/`value`、`prefix`、`havingValue`、`matchIfMissing`）按
`application.yml` 叠加 `application-{profile}.yml` 求值，接口跟随
handler 类。其他条件注解不求值，解析不了的保持 active 并列为
unknown——把 Bean 猜没了比留着更糟。

### mcp —— 给编码 Agent 用

```bash
java -jar cinnagraph.jar mcp /path/to/project
```

stdio MCP 服务，提供六个工具：`impact_of_change`（支持
`Class#method[/arity]`）、
`trace_endpoint`（方法级链路）、`find_table_writers` /
`find_table_readers`（只从 writes/reads 边种子反向追，方法级）、
`list_endpoints`（全部接口 + handler）、`graph_stats`（节点/边按类型
计数、warnings、文件数与扫描耗时）。

Claude Code / Cursor / VS Code / Codex 的可直接复制配置在
[mcp-clients.zh-CN.md](mcp-clients.zh-CN.md)；Agent 何时调用哪个工具
见 [../SKILL.md](../SKILL.md)。简版，Claude Code（`.mcp.json`）：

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

Codex 接入（`~/.codex/config.toml`）：

```toml
[mcp_servers.cinnagraph]
command = "java"
args = ["-jar", "/path/to/cinnagraph.jar", "mcp", "/path/to/project"]
```

## 配置

Cinnagraph 没有全局配置文件，要调的就这几处：

- **排除目录**：`src/test`、`target`、`build` 默认排除；
  `--exclude <目录>` 再排除自定义目录（可重复、逗号分隔，匹配路径段
  或相对路径前缀），全部项目命令都支持。
- **check 规则级别**：命令行 `--rule 名称=error|warn|off`，或
  properties 文件 `--config cinnagraph-check.properties`：

  ```properties
  # cinnagraph-check.properties
  controller-direct-mapper=error
  dependency-cycle=warn
  cross-module=off
  ```

- **profile 求值**：读被扫项目自己的 `application.yml` 叠加
  `application-{profile}.yml`，不用额外配置，见下文
  `scan --profile`。
- **watch 防抖**：`--debounce-ms <n>`（默认 300），
  `--max-rescans <n>` 跑够次数退出。
- **Mermaid 上限**：`--max-nodes`（默认 80），超了按类型聚合；
  `--focus <符号> --depth <n>` 只画邻域。

## CI 接入

仓库自带 GitHub Action，本仓 CI 已在用它扫自己（action-smoke job）。
在你的仓库里加一个 workflow：

```yaml
name: cinnagraph
on: pull_request
permissions:
  contents: read
  pull-requests: write        # 只有开 comment 时才需要
jobs:
  diff-impact:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v4
        with:
          fetch-depth: 0      # diff-impact 需要历史
      - uses: Ade-hale/cinnagraph@main
        with:
          path: .
          comment: "true"     # 把报告评论到 PR
          check: "true"       # 顺带跑架构守卫，违规挂 job
```

报告默认写进 job summary。输入项：`path`（项目目录）、`base-ref`
（默认 PR 的 base 分支）、`comment`、`check`、`check-rules`
（如 `--rule dependency-cycle=warn`）、`version`、`jar-path`
（用本地 jar 代替下载，fork 和自举时用）、`java-version`、
`setup-java`。定义见 [../action.yml](../action.yml)。

不想用 Action 就直接跑 jar，`check` 的 error 级违规退出码是 1，
`graph-diff --fail-on-change` 有变化退出码 1，都能当门禁。

## 能看懂什么

路由（含常量拼接路径与 WebFlux 函数式路由 builder/predicate 两种写法、
nest 前缀，路径可能相对分组前缀、标 medium）、构造器/字段注入、
接口→实现类、MyBatis XML（`<sql>` 片段 + `<include>` 展开）与注解 SQL
的表读写、MyBatis-Plus `BaseMapper`/`@TableName`、Spring Data
Repository、JPA `@Entity`/`@Table`、`@FeignClient`、Dubbo
`@DubboService`/`@DubboReference`、Kafka/Rabbit/Spring Cloud Stream
（`@StreamListener`、函数式 Consumer/Function/Supplier 绑定）监听与
发布、`@Cacheable`/`@CachePut`/`@CacheEvict` 缓存边、`@Async`、
`@EventListener`/`publishEvent` 事件边、`@Scheduled`、
`@ConditionalOnProperty`、`@Transactional`、`@Bean` 定义、
`@AutoConfiguration`。注解里的 `${...}` 占位符会用
`application.yml` / `application.properties` 的值解析，解析不了的保留原文
并给出 warning。

## Kotlin

`.kt` 文件做正则级识别：带注解的类（`@RestController`/`@Service` 等）、
主构造注入、注解 handler/service 函数、字面量路由、`@Select`/`@Insert`
Mapper SQL。节点标 `language: kotlin`、medium 置信度。`coRouter`
函数式路由、委托、扩展函数不提取——给 warning，不给猜的边。见
`examples/kotlin-order-service`。

## AOP、反射，和可选的运行时层

静态这边，`@Aspect` 切点会变成 `intercepts` 边（切面 → 目标类/方法，
边上标 advice 类型）：`execution(...)` 的包/类/方法通配、
`@annotation(...)`、`within(...)`、`bean(...)`、命名 `@Pointcut`
引用，还有 `&&` / `||` / `!` 组合。`trace` 里切面会出现在链路中。
没解析的 designator（`args`、`@within`、`call` 等）只报 warning、
标 medium 置信度，不猜边。字面量反射也跟：`Class.forName("...")`
链、`getMethod`/`getField` 字面量名、`newInstance`、以及变量来自
字面量 `getMethod` 的 `Method.invoke`，都变成 `reflects` 边；动态
拼的类名/方法名只报 warning。

有些事实只有跑起来才知道：容器到底选了哪个实现、条件 Bean 到底
装没装配、代理包的到底是谁。这一层是个开关，默认关。把同一个 jar
当 Java Agent 跑一次应用，再合并：

```sh
java -javaagent:cinnagraph.jar=out=runtime.json -jar your-app.jar
java -jar cinnagraph.jar scan . --runtime runtime.json
```

Agent 不改应用行为：它在 Spring `ApplicationContext` refresh 完成
时记下 Bean 名 → 实际类与目标类、代理类型（JDK/CGLIB）、advisor →
被拦方法、Bean 依赖和激活的 profile，写成 JSON。对 Spring 的访问
全是反射，jar 还是零依赖。不带 `--runtime`，图就是纯静态那张，
和以前一模一样。

两层同时开，合并规则写死：

- **both** —— 两层都有的边：去重，`provenance: both`，置信度提到 high。
- **runtime-only** —— 新增，`provenance: runtime`（解析后的注入、
  实际被拦的方法、代理目标）。
- **static-only** —— 原样保留，`provenance: static`。
- **conflict** —— 运行时为准。静态边离开图谱，在 `graph.json` 的
  `conflicts` 里说明原因，不静默删：容器没选的实现、没装配的
  条件 Bean、运行时解析到具体类的注入、advisor 链里没有的切点。

`scan` 会打出四个计数。runtime 文件损坏、版本不对、过期（默认
7 天，`--runtime-max-age-hours` 可调）、或是别的项目的，直接
exit 2 拒绝，不写图——没有半合并的产物。代价也实在：得把应用
真跑一次。示例见 `examples/aop-runtime-demo`。

## 残余与限制

### 健壮性

畸形输入降级为 warning，不崩溃不挂死：二进制/截断的 Java/XML/YAML、
深层括号嵌套、MyBatis `<include>` 环与深链、未闭合 XML 语句、符号
链接环（不下钻、别名去重）、单文件超 4MB（跳过并警告）。CLI 用法
错误退出码 2 并打印 usage。

### 置信度说明

- `high`：直接从注解/代码读到。
- `medium`：推断得到（如无表名的实体按类名蛇形推导、字段注入无注解、
  常量未解析的路径）。
- warnings：同名类无法消歧、多实现类、占位符未解析、Mapper XML 异常等。
  工具宁可报警告也不猜。

### 已知限制

- AOP 切点和字面量反射静态跟得上（见上）；动态拼的类名/方法名、
  SpEL、动态路由、动态拼的 SQL 跟不到（`security-scan` 会报 SQL
  拼接点）。不猜。运行时代理和容器实际选择要靠可选的运行时层。
- `trace` 与方法级 `impact` 按 `name/arity` 区分重载；同名同参数
  个数、只差参数类型的重载分不开。
- 函数式路由路径可能相对分组前缀，标 medium；同路径多 handler
  可能并成一个接口节点。
- OpenAPI 是骨架：参数已捕获，响应 schema 不分析，ANY 动词按 GET。
- Kotlin 是正则级识别：嵌套类、委托、扩展函数、`coRouter` 不提取。
- 单文件超 4MB 跳过并警告；多模块的 `application.yml` 会合并求值。
- `dead-code` / `security-scan` / `tx-report` 是报告不是判决，
  每条带置信度和误报原因。

## 分发渠道

GitHub Action（`uses: Ade-hale/cinnagraph@main`，见上文 CI 接入）、
多阶段非 root Dockerfile 已经能用。JBang / Homebrew / SDKMAN!
还是渠道草稿，见 [distribution.zh-CN.md](distribution.zh-CN.md)，
首发 Release 后再补真实链接和校验和。

## FAQ

**会编译或运行我的项目吗？** 不会。纯静态容错解析，不需要 classpath，
项目能不能编译不影响扫描。

**多模块项目支持吗？** 支持，整个仓库根目录一起扫，跨模块的接口/实现/
Mapper 关系照常连通（见 `examples/shop-multimodule`）。

**为什么某个类没出现在图里？** 它可能没有 Spring 注解、也不被任何
Bean 注入或实现。Cinnagraph 画的是运行时结构，不是全部类清单。

**AOP、反射、动态 SQL 呢？** 解析不了，如实标注为残余，不假装看懂。

**扫描多快？** 实测：RuoYi-Vue 297 文件约 1.8s，Halo 1063 文件约 5.9s
（扫描耗时不含 JVM 启动与写文件；`graph.json` 的 `stats` 与 MCP
`graph_stats` 都带文件数和毫秒数）。

**graph.html 能发给别人吗？** 它包含你的类名、路由和表名，私有项目
请先审查再分享。

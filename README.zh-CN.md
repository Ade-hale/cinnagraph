# Cinnagraph

![Cinnagraph — 朱砂绘图，一图看清](assets/banner.svg)

[![CI](https://github.com/Ade-hale/cinnagraph/actions/workflows/ci.yml/badge.svg)](https://github.com/Ade-hale/cinnagraph/actions/workflows/ci.yml)
[![Java 17 / 21](https://img.shields.io/badge/Java-17%20%2F%2021-b5651d)](https://github.com/Ade-hale/cinnagraph/actions/workflows/ci.yml)
[![tests](https://img.shields.io/badge/tests-273%20passing-4c7a3f)](#真实项目验证2026-12-22-实测)
[![License: MIT](https://img.shields.io/badge/License-MIT-c8402a)](LICENSE)

[English](README.md) · [使用手册](docs/manual.zh-CN.md) · [MCP 客户端配置](docs/mcp-clients.zh-CN.md)

**朱砂绘图，一图看清。** 改代码之前，先看清你的 Spring 项目到底怎么跑。

通用代码图谱懂类和调用，但它不知道 `POST /api/orders` 写了 `orders` 表、
发了 `order-created` 消息、只在某个配置打开时才装配。Cinnagraph 读 Spring
语义，把运行时链路画出来：

```mermaid
flowchart LR
    EP["POST /api/orders"] --> C[OrderController]
    C --> S[OrderService]
    S --> M[OrderMapper] --> T[(orders)]
    S --> F[InventoryClient<br/>Feign]
    S -->|publishes| MQ{{order-created}} --> L[OrderListener]
```

零依赖、单 jar、完全离线。不编译、不运行你的项目，代码不离开本机。
需要 JDK 17 或更高，CI 在 17 和 21 上都跑。

![graph.html 效果示意](assets/graph-preview.svg)

<sub>上图是 `graph.html` 的示意（墨底朱砂、按类型分列、点节点聚焦邻居、右侧详情栏）。
跑一次 `scan` 打开生成的 `graph.html` 就是实物，全离线、无 CDN。</sub>

## 快速开始

```bash
git clone https://github.com/Ade-hale/cinnagraph.git
cd cinnagraph
bash ./build.sh                     # 构建 cinnagraph.jar，只需要 JDK 17+

java -jar cinnagraph.jar scan /path/to/your-spring-project --out /tmp/cg
open /tmp/cg/graph.html             # 可视化图谱
```

不想装 JDK 构建？用 Docker（本地构建镜像，尚无镜像仓库版本）：

```bash
docker build -t cinnagraph .
docker run --rm -v "$PWD:/work" cinnagraph scan /work --out /work/.cinnagraph
docker run --rm -v "$PWD:/work" cinnagraph trace /work "POST /api/orders"
```

或者先跑自带示例，30 秒看完全部花样：

```bash
bash ./demo.sh   # scan -> trace -> 时序图 -> OpenAPI -> diff-impact -> Kotlin
```

## 三分钟上手

在自带示例上实跑（输出就是下面这样，没修过）：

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

`trace` 是**方法级**的：只跟 handler 实际调用链走（含类内自调用），
兄弟方法的表读写不会被展开。反过来问用 `impact`：

```bash
java -jar cinnagraph.jar impact . orders                    # 这张表改了，哪些接口受影响
java -jar cinnagraph.jar impact . OrderService#createOrder  # 精确到方法；/1 区分重载
```

改动本身也有命令。`diff-impact` 把 diff 映射到受影响的接口、表、Topic、
定时任务，给风险分级，还列出该跑的测试类和现成的 `mvn -Dtest=...` 命令；
输出 Markdown 可以直接贴进 PR 描述：

```bash
java -jar cinnagraph.jar diff-impact . --base origin/main --format markdown
git diff | java -jar cinnagraph.jar diff-impact .          # 也可走 stdin
```

## 命令速览

| 命令 | 干什么 |
|---|---|
| `scan <项目> [--out 目录]` | 生成 `graph.json` + 离线 `graph.html`；`--format mermaid/openapi`、`--watch`、`--profile dev,prod` |
| `trace <项目> "POST /api/orders"` | 接口到表/Topic/Feign 的方法级全链路；`--format mermaid-sequence` 出时序图 |
| `impact <项目> <表/类/Class#method[/arity]>` | 反向影响面：谁会受影响 |
| `diff-impact <项目> [--base ref]` | 这次 diff 碰了什么、风险多高、该跑哪些测试 |
| `check <项目>` | 架构守卫：Controller 直连 Mapper、循环依赖、跨模块未声明依赖；error 级退出码 1 |
| `graph-diff <old.json> <new.json>` | 两次扫描之间的架构变更报告 |
| `dead-code <项目>` | 没人调用的方法 / Mapper 语句 / Bean，只报告不删 |
| `security-scan <项目>` | 无鉴权写接口、`${}` 与字符串拼 SQL、敏感日志、硬编码密钥（只报位置） |
| `hotspots <项目> [--top n]` | 被依赖最多的类/方法/表 |
| `tx-report <项目>` | 写表但整条链没有 `@Transactional` 的入口 |
| `mcp <项目>` | stdio MCP 服务，给编码 Agent 用 |

全部命令支持 `--exclude <目录>`（可重复、逗号分隔）；报告类命令支持
`--format markdown|json`。细节见[使用手册](docs/manual.zh-CN.md)。

## 接进 CI

仓库自带 GitHub Action：PR 上跑 `diff-impact`，报告进 job summary，
可选评论 PR、可选 `check` 门禁。本仓 CI 里已经在用它扫自己。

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

输入项：`path`、`base-ref`、`comment`、`check`、`check-rules`、
`version`、`jar-path`、`java-version`、`setup-java`，见
[action.yml](action.yml)。

## 给编码 Agent 用（MCP）

```bash
java -jar cinnagraph.jar mcp /path/to/your-spring-project
# 工具：impact_of_change / trace_endpoint / find_table_writers /
#       find_table_readers / list_endpoints / graph_stats
```

Claude Code、Cursor、VS Code、Codex 的可直接复制配置在
[docs/mcp-clients.zh-CN.md](docs/mcp-clients.zh-CN.md)；Agent 何时该调用
哪个工具，写在 [SKILL.md](SKILL.md) 里。

## 与通用代码图谱的区别

| | 通用图谱（tree-sitter 类） | Cinnagraph |
|---|---|---|
| 语言 | 多语言 | 只做 Java / Spring |
| 懂什么 | 类、符号、调用边 | 路由、注入、接口→实现、表读写、Topic、Feign、条件装配、事务 |
| 接口层 | 接口就是终点 | 接口→实现类连通，多实现如实警告 |
| Mapper | 普通接口 | XML namespace、注解 SQL、MyBatis-Plus 都认 |
| 不确定时 | 沉默 | 置信度标注 + warnings，不猜 |
| 形态 | Node/Python 工具链 | 单 jar，离线，JDK 17+ |

## 真实项目验证（2026-12-22 实测）

| 项目 | 节点 | 边 | warnings | 抽查 |
|---|---|---|---|---|
| spring-petclinic | 41 | 79 | 0 | 接口 16、Controller 6/6、Repository 3/3、实体 6→表 6 |
| macrozheng/mall（519 个主源码文件） | 613 | 2119 | 1 | Controller 47、Mapper 104、表 76、接口 239；随机抽 12 个接口回源码核对均属实 |
| RuoYi-Vue（297 文件，传统分层） | 299 | 994 | 1 | 接口 146、Controller 24、Mapper 20、表 22；抽查 12/12；扫描约 1.8s |
| Halo（1063 文件，WebFlux 函数式路由） | 684 | 1973 | 67 | 函数式接口 191、事件 39；抽查 12/12；扫描约 5.9s |

mall 唯一一条 warning 是同名类 `OmsOrderDetail` 无 import 无法消歧——
工具选择报警告、不连错边。RuoYi 暴露的 MyBatis `<sql>` 片段 +
`<include>` 已支持展开（读边 77→149，warnings 49→1）；Halo 暴露的
WebFlux 函数式路由已支持提取（接口 0→191，路径可能相对分组前缀、
标 medium）。RuoYi 还能导出合法的 OpenAPI 3.1 骨架：131 路径、
146 操作、100 参数、36 请求体。

在 RuoYi 上跑 `dead-code`：查了 359 个方法、167 条 Mapper 语句、
73 个 Bean，报 43 条，每条标置信度和误报原因。`security-scan` 报
21 条：83 个写接口里 15 个没鉴权注解、5 处 `${}` 拼接、
`application.yml` 里一处明文 token 密钥（只报位置不回显）。
`tx-report` 查出 59 条写链里 41 条没有 `@Transactional`，其中 2 条
写多张表；`hotspots` 第一是 `RedisCache`（8 个调用方），被最多接口
够到的表是 `sys_user`（31 个）。

自带 fixture 上节点/边召回与精确率均为 15/15、21/21。
`bash ./test.sh` 共 273 项测试，含边界与畸形输入 fuzz 矩阵；
覆盖率行 89.3%、分支 69.7%（`bash ./coverage.sh`）。
Dockerfile 已实构建实跑：镜像 310 MB，运行用户 uid 10001，镜像内
扫自带示例同样得 15 节点 / 27 边。构建机是嵌套沙箱，runc 跑不了
容器，故用 buildah（chroot 隔离）构建验证；普通机器上 `docker build`
用同一份 Dockerfile，不用改。

## 能看懂什么

- 路由注解，含 `static final String` 常量拼接与 `${...}` 占位符
  （用 `application.yml`/`properties` 解析）
- 构造器/字段注入、接口→实现类（多实现警告）
- MyBatis XML（无 `@Mapper` 也认 namespace）、注解 SQL、
  MyBatis-Plus `BaseMapper`/`@TableName`
- Spring Data Repository、JPA `@Entity`/`@Table`
- `@FeignClient`、Dubbo `@DubboService`/`@DubboReference`、
  Kafka/Rabbit/Spring Cloud Stream 监听与发布、`@Scheduled`、
  `@ConditionalOnProperty`、`@Transactional`、`@Bean`、
  `@AutoConfiguration`
- WebFlux 函数式路由（builder 与 predicate 两种写法、nest 前缀）、
  `@Cacheable`/`@CacheEvict` 缓存边、`@Async`、`@EventListener` 与
  `publishEvent` 事件边
- Kotlin Spring（正则级，标 `language: kotlin`、medium 置信度）：
  带注解的类、主构造注入、字面量路由，见
  `examples/kotlin-order-service`
- 多模块仓库整仓扫描；`src/test`、`target`、`build` 自动排除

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

## 限制，如实说

- 静态容错解析，不编译、不依赖 classpath。AOP 切点和字面量反射
  跟得上（见上）；动态拼的类名/方法名、SpEL、动态拼的 SQL 跟不到
  （`security-scan` 会把 SQL 拼接点报出来）。不确定处标
  `medium`/`low` 置信度并进 warnings。
- `trace` 与 `Class#method[/arity]` impact 是方法级；类级 impact
  仍是类级粒度。动态反射、代理后的实际目标要靠运行时层确认。
- `diff-impact` 按当前工作区文件映射改动行；纯删除靠 hunk 上下文
  兜底，映射不到方法的改动按类级报、不丢弃。未跟踪文件不在
  git diff 里，先 `git add -N`。
- 多实现类全部展示，运行时选哪个由注入点决定，静态图不替你选。
  想知道答案，开运行时层（`--runtime`）。
- `dead-code`、`security-scan`、`tx-report` 都是报告不是判决，
  每条带置信度和误报原因，删改之前自己确认。
- OpenAPI 是骨架：参数已捕获，响应 schema 不分析。
- 准确率数字来自上面的真实项目与自带 fixture；你的项目可能不同，
  warnings 就是为此存在的。

## FAQ

**和 CodeGraph / GitNexus 有什么区别？** 它们做多语言的符号/调用
图谱。Cinnagraph 只做 Java/Spring，读运行时语义：哪个接口写哪张表、
哪个监听器消费哪个 Topic、接口→实现怎么接线。要全语言用它们；
要知道一次 Spring 改动碰了什么，用这个。

**准确率怎么样？** 自带 fixture 节点/边召回与精确率 15/15、21/21；
四个真实项目抽查接口每次 12/12，见上表。推断出来的都标
`medium`/`low` 并进 warnings。不确定就明说，不猜。

**代码会离开本机吗？** 不会。单 jar、零依赖、全离线；不编译、
不运行、不上传你的项目。`graph.html` 含类名/路由/表名，分享前
自己先看一眼。

**大仓扫多久？** RuoYi-Vue（297 文件）约 1.8s，Halo（1063 文件）
约 5.9s（不含 JVM 启动）。畸形输入降级为 warning：二进制/截断
文件、深层嵌套、MyBatis include 环、符号链接环都过了 fuzz；
单文件超 4MB 跳过并警告。

**Kotlin 支持到什么程度？** 基础且如实标注：带注解的类、构造注入、
注解 handler、字面量路由，medium 置信度。函数式 `coRouter`、委托、
扩展函数不提取——给你 warning，不给猜的边。

## 文档

- [使用手册](docs/manual.zh-CN.md) · [Manual](docs/manual.md) ·
  [English README](README.md)
- [MCP 客户端配置](docs/mcp-clients.zh-CN.md) · [SKILL.md](SKILL.md)
- 分发渠道（Action、Docker、JBang / Homebrew / SDKMAN! 草稿）见
  [docs/distribution.zh-CN.md](docs/distribution.zh-CN.md)
- 示例索引：[examples/README.md](examples/README.md)
- 贡献与安全：[CONTRIBUTING.md](CONTRIBUTING.md) ·
  [SECURITY.md](SECURITY.md) · [CHANGELOG.md](CHANGELOG.md)

## 姊妹项目

Cinnagraph 负责绘图，[cinnaseal](https://github.com/Ade-hale/cinnaseal)
负责守关——危险的 Agent 工具调用，先经人审批、留审计。一个朱砂绘图，
一个朱砂落印。

## 许可证

[MIT](LICENSE)

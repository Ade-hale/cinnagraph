# Cinnagraph

![Cinnagraph](assets/banner.svg)

**朱砂绘图，一图看清。** 改代码之前，先看清你的 Spring 项目到底怎么跑。

通用代码图谱懂类和调用，但它不知道 `POST /api/orders` 写了 `orders` 表、
发了 `order-created` 消息、只在某个配置打开时才装配。Cinnagraph 读
Spring 语义，把运行时链路画出来：

```
接口 -> Controller -> Service 接口 -> 实现 -> Mapper -> 数据表
                                            -> Feign 客户端
                                            -> Topic -> 监听器
```

零依赖、单 jar、完全离线，不编译、不运行你的项目。JDK 17+。

> 状态：0.1.0 发布候选，本地打磨中，公开发布前最后整理。

## 30 秒演示

```bash
./demo.sh   # scan -> trace -> 时序图 -> OpenAPI -> diff-impact -> Kotlin，在自带示例上跑一遍
```

或分步来：

```bash
./build.sh
java -jar cinnagraph.jar scan examples/shop-multimodule --out /tmp/cg
open /tmp/cg/graph.html            # 可视化图谱，点击节点聚焦邻居

java -jar cinnagraph.jar trace  examples/shop-multimodule "POST /api/shop/items"
java -jar cinnagraph.jar impact examples/shop-multimodule shop_items
```

`trace` 打印从接口一路到表和 Topic 的全链路，且是**方法级**的：只跟
handler 实际调用链（含类内自调用）走，兄弟方法的表读写不会被展开。
`impact` 回答反过来的问题：这张表、这个类改了，哪些接口和服务受影响？
`impact <项目> OrderService#createOrder` 还能精确到方法，只列真正调用
它的人；加 `/参数个数`（`#createOrder/1`）可区分重载。

改动本身也有两个命令：

```bash
# 这次 diff 碰了什么？markdown 直接贴进 PR 描述
java -jar cinnagraph.jar diff-impact . --base origin/main --format markdown
git diff | java -jar cinnagraph.jar diff-impact .          # 也可走 stdin

# 架构守卫进 CI（error 级违规退出码 1）
java -jar cinnagraph.jar check .
java -jar cinnagraph.jar check . --rule dependency-cycle=warn

# Mermaid 贴 GitHub（图太大时按类型聚合）
java -jar cinnagraph.jar scan . --format mermaid --focus OrderService --depth 2

# 从接口生成 OpenAPI 3.1 骨架（参数已捕获，响应 schema 不分析）
java -jar cinnagraph.jar scan . --format openapi --out /tmp/api

# trace 输出 Mermaid 时序图
java -jar cinnagraph.jar trace . "POST /api/orders" --format mermaid-sequence

# 两个 graph.json 快照的架构变更报告（进 CI）
java -jar cinnagraph.jar graph-diff old/graph.json new/graph.json --format markdown

# 死代码报告（只报告不删）：没人调用的方法 / Mapper 语句 / Bean
java -jar cinnagraph.jar dead-code . --format markdown

# 安全扫一遍：无鉴权写接口、MyBatis ${} 拼接、Java 字符串拼 SQL、敏感日志、硬编码密钥
# （只报位置，值绝不回显）
java -jar cinnagraph.jar security-scan . --format markdown

# 谁被依赖最多；哪些写链没有 @Transactional
java -jar cinnagraph.jar hotspots . --top 10 --format markdown
java -jar cinnagraph.jar tx-report . --format markdown

# 某个 profile 下到底装配了什么，dev 和 prod 节点差在哪
java -jar cinnagraph.jar scan . --profile prod
java -jar cinnagraph.jar scan . --profile dev,prod

# 边改边看：源码变更自动重扫（防抖）
java -jar cinnagraph.jar scan . --out /tmp/cg --watch
```

`diff-impact` 把改动行映射到方法（`name/arity`），报受影响的接口、表、
Topic、定时任务，并给风险分级（写表路径、接口契约、事务方法、配置
变更 → high）。`src/test` 里引用了改动或受影响类/方法的测试类也会列
出来，附可直接跑的 `mvn -Dtest=...` / `gradle --tests` 命令。
`check` 守三条规则：Controller 不得直连 Mapper/Repository、类级循环
依赖（SCC）、跨模块依赖必须与构建文件声明一致（Maven/Gradle，传递
依赖算合法）。

给编码 Agent 用（MCP，含 Claude Code / Codex 接入示例见
[使用手册](docs/manual.zh-CN.md)）：

```bash
java -jar cinnagraph.jar mcp /path/to/your-spring-project
# 工具：impact_of_change / trace_endpoint / find_table_writers /
#       find_table_readers / list_endpoints / graph_stats
```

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
| macrozheng/mall（519 个主源码文件） | 613 | 2119 | 1 | Controller 47、Service 接口+实现 96（48 个 `@Service` 实现）、Mapper 104、表 76、接口 239；随机抽 12 个接口回源码核对均属实 |
| 本地 Agent Guard（Spring Boot Starter） | 9 | 18 | 0 | `@AutoConfiguration` + `@Bean` 定义链完整 |
| RuoYi-Vue（297 文件，传统分层） | 299 | 994 | 1 | 接口 146、Controller 24、Mapper 20、表 22、读边 149/写边 81；随机抽 12 接口回源码核对均属实；扫描约 1.8s |
| Halo（1063 文件，WebFlux 函数式路由） | 684 | 1973 | 67 | 函数式接口 191（此前为 0）、事件 39；随机抽 12 接口核对均属实；扫描约 5.9s |

mall 唯一一条 warning 是同名类 `OmsOrderDetail` 无 import 无法消歧——
工具选择报警告、不连错边。

RuoYi 暴露的 MyBatis `<sql>` 片段 +
`<include>` 已支持展开（读边 77→149，warnings 49→1）；Halo 暴露的
WebFlux 函数式路由已支持提取（接口 0→191，路径可能相对分组前缀、
标 medium）。RuoYi-Vue 还能导出合法的 OpenAPI 3.1 骨架：131 路径、
146 操作、100 参数、36 请求体（JSON 已校验）。

在 RuoYi 上跑 dead-code：查了 359 个方法、167 条 Mapper 语句、73 个 Bean，报 43
条，排前面的是没人用的 `deleteXByIds` 语句、只能靠反射调的 quartz
任务方法，每条都标了置信度和误报原因。RuoYi 没有 `src/test` 的 Java
测试，test-impact 在它上面如实报 0。

security-scan 在 RuoYi 上报 21
条：83 个写接口里 15 个没鉴权注解（68 个有；login/register 落 low，
其余因有安全配置、URL 规则可能覆盖而落 medium）、5 处 `${}` 拼接
（`params.dataScope` 数据权限片段）、`application.yml` 里明文的 token
密钥（只报位置不回显值）。tx-report 查出 59 条写链里 41 条没有
`@Transactional`，其中 2 条写多张表；hotspots 第一是 `RedisCache`
（8 个调用方），被最多接口够到的表是 `sys_user`（31 个）。

自带 fixture 上节点/边召回与精确率均为 15/15、21/21
（`./test.sh`，238 项测试含边界与 fuzz 矩阵）。Dockerfile 已于
2026-12-22 实构建实跑（镜像 310 MB，基础镜像缓存后构建约 13 秒）：
`--version` 输出 `cinnagraph 0.1.0`，运行用户 uid 10001，镜像内扫
自带示例同样得 15 节点 / 27 边。构建机是嵌套沙箱，dockerd 的 runc
无法 `setns`，故用 buildah（chroot 隔离）构建并在镜像 rootfs 内实测；
普通机器上 `docker build` 用同一份 Dockerfile，不用改。

## 能看懂什么

- 路由注解，含 `static final String` 常量拼接与 `${...}` 占位符
  （用 `application.yml`/`properties` 解析）
- 构造器/字段注入、接口→实现类（多实现警告）
- MyBatis XML（无 `@Mapper` 也认 namespace）、注解 SQL、
  MyBatis-Plus `BaseMapper`/`@TableName`
- Spring Data Repository、JPA `@Entity`/`@Table`
- `@FeignClient`、Dubbo `@DubboService`/`@DubboReference`、Kafka/Rabbit/
  Spring Cloud Stream（`@StreamListener` 与函数式 Consumer/Supplier 绑定）
  监听与发布、`@Scheduled`、`@ConditionalOnProperty`、`@Transactional`、
  `@Bean`、`@AutoConfiguration`
- WebFlux 函数式路由（builder 与 predicate 两种写法、nest 前缀）、
  `@Cacheable`/`@CacheEvict` 缓存边、`@Async`、`@EventListener` 与
  `publishEvent` 事件边
- Kotlin Spring（正则级，标 `language: kotlin`、medium 置信度）：
  带注解的类、主构造注入、注解 handler/service、字面量路由，见
  `examples/kotlin-order-service`；`coRouter` DSL 降级为 warning。
- 多模块仓库整仓扫描；`src/test`、`target`、`build` 自动排除，
  `--exclude <目录>` 可再排除自定义目录（可重复、逗号分隔）
- `graph.html` 支持按类型筛选、节点详情侧栏（入/出边）、导出 PNG，
  全离线；扫不到节点时给说明页，打印时自动去掉工具栏

## 如实标注的残余

- 静态容错解析，不编译、不依赖 classpath。反射、运行时代理、AOP 通知链
  解析不了；动态拼的 SQL 图谱跟不到（`security-scan` 会把拼接点报出来）。
  不确定处标 `medium`/`low` 置信度并进 warnings。
- trace 与 `Class#method[/arity]` impact 是方法级，重载按参数个数区分；
  类级 impact 仍是类级粒度。反射调用、动态代理后的调用链跟不到。
- `diff-impact` 按当前工作区文件把改动行映射到方法；纯删除靠 hunk
  上下文兜底，映射不到方法的改动按类级报、不丢弃。未跟踪文件不在
  git diff 里，先 `git add -N`。
- 多实现类全部展示，运行时选哪个由注入点决定，图上不替你选。
- 准确率数字来自上面三个真实项目与自带 fixture；你的项目可能不同，
  warnings 就是为此存在的。

## FAQ

**和 CodeGraph / GitNexus 有什么区别？** 它们做多语言的符号/调用图谱。
Cinnagraph 只做 Java/Spring，读运行时语义：哪个接口写哪张表、哪个
监听器消费哪个 Topic、接口→实现怎么接线。要全语言用它们；要知道
一次 Spring 改动碰了什么，用这个。

**准确率怎么样？** 自带 fixture 节点/边召回与精确率 15/15、21/21；
四个真实项目抽查接口每次 12/12，见上表。推断出来的都标
`medium`/`low` 并进 warnings。不确定就明说，不猜。

**代码会离开本机吗？** 不会。单 jar、零依赖、全离线；不编译、不运行、
不上传你的项目。`graph.html` 含类名/路由/表名，分享前自己先看一眼。

**大仓扫多久？** RuoYi-Vue（297 文件）约 1.3s，Halo（1063 文件）约
5.9s（不含 JVM 启动）。畸形输入降级为 warning：二进制/截断文件、深层
嵌套、MyBatis include 环、符号链接环都过了 fuzz；单文件超 4MB 跳过
并警告。

**Kotlin 支持到什么程度？** 基础且如实标注：带注解的类、构造注入、
注解 handler、字面量路由，medium 置信度。函数式 `coRouter`、委托、
扩展函数不提取——给你 warning，不给猜的边。

## 文档与开发

- [使用手册](docs/manual.zh-CN.md) · [Manual](docs/manual.md) ·
  [English README](README.md)
- 分发：GitHub Action（`action.yml`）、Dockerfile，以及 JBang /
  Homebrew / SDKMAN! 渠道草稿，见
  [docs/distribution.zh-CN.md](docs/distribution.zh-CN.md)
  （公开首发后生效，当前尚未发布）。
- Agent 接入：[MCP 客户端配置](docs/mcp-clients.zh-CN.md)
  （Claude Code / Cursor / VS Code / Codex）与 [SKILL.md](SKILL.md)
  （Agent 何时调用哪个工具）。
- `./test.sh` 跑全部 238 项测试；`./coverage.sh` 出 JaCoCo 覆盖率
  （上次实测行 92.6%、分支 72.6%）；`./package.sh` 打发布 jar 并生成
  SHA256。
- 贡献与安全说明见 [CONTRIBUTING.md](CONTRIBUTING.md)、
  [SECURITY.md](SECURITY.md)。

## 姊妹项目

Cinnagraph 负责绘图，[cinnaseal](https://github.com/Ade-hale/cinnaseal)
负责守关——危险的 Agent 工具调用，先经人审批、留审计。一个朱砂绘图，
一个朱砂落印。

## 许可证

MIT

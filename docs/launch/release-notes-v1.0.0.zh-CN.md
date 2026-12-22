<!-- 草稿，待审。公开仓与 Release 建好前不要发布；发布时逐个核对链接与数字。 -->

# Cinnagraph v1.0.0

**朱砂绘图，一图看清。** 改代码之前，先看清你的 Spring 项目到底怎么跑。

通用代码图谱懂类和调用，但它不知道 `POST /api/orders` 写了 `orders`
表、发了 `order-created` 消息、而且某个开关打开才装配。Cinnagraph
读 Spring 语义，画出运行时链路：
接口 → Controller → Service 接口 → 实现 → Mapper → 表 / Topic / Feign。

零依赖、单 jar、完全离线，从不编译或运行你的项目。需要 JDK 17+
（被扫描的项目可以用任意 Java 版本）。

## 亮点

- `scan` —— graph.json + 自包含离线 graph.html（类型筛选、节点详情
  侧栏、导出 PNG）；`--watch` 改文件自动重扫（防抖）；
  `--format mermaid` 贴 GitHub；`--format openapi` 出 OpenAPI 3.1 骨架。
- `trace <接口>` —— 方法级全链路，只跟 handler 实际调用到的表、
  Topic 和客户端；`--format mermaid-sequence` 出时序图。
- `impact <符号|表|Class#method[/arity]>` —— 反向影响面，点名方法时
  方法级精确。
- `diff-impact` —— 把 git diff 映射到受影响的接口、表、Topic、定时
  任务并给确定性风险分级，Markdown 直接贴 PR。附 GitHub Action
  （`action.yml`），报告进 job summary，可选评论 PR。
- `check` —— CI 架构守卫：Controller 直连 Mapper、循环依赖（SCC）、
  跨模块违规（按 Maven/Gradle 声明、传递闭包）。error 级违规退出码 1。
- `mcp` —— 给编码 Agent 的 stdio MCP server，六个工具
  （`impact_of_change`、`trace_endpoint`、`find_table_writers`、
  `find_table_readers`、`list_endpoints`、`graph_stats`），附
  Claude Code / Cursor / VS Code / Codex 配置片段和 SKILL.md。
- 只报告的扫查：`security-scan`（无鉴权写接口、MyBatis `${}` 拼接、
  字符串拼 SQL、敏感日志、硬编码密钥，值绝不回显）、`dead-code`、
  `hotspots`、`tx-report`，以及两个快照之间的 `graph-diff`。
- 能看懂：路由、注入、接口→实现、MyBatis XML/注解 SQL、Feign、
  Dubbo、消息监听、定时任务、条件装配、事务、WebFlux 函数式路由，
  以及 Kotlin Spring 基础识别（正则级，标 medium 置信度）。
- AOP 与反射：切点表达式解析成 intercepts 边，trace 链路里看得到
  切面；字符串写死的反射连边，动态拼的报 warning。可选运行时层
  （默认关）：同一 jar 当 Java Agent 挂到你的应用上 dump 真实
  Bean/代理/切面，`scan --runtime` 合并进静态图，两层冲突时
  运行时为准、静态边进 conflicts 段说明，不静默删。
- 不确定就明说：置信度标注 + warnings，不猜；畸形输入降级为
  warning（fuzz 实测）。

## 真实项目验证（2026-12-22 实测）

| 项目 | 节点 | 边 | warnings | 抽查 |
|---|---|---|---|---|
| spring-petclinic | 41 | 79 | 0 | 16 接口，Controller 6/6，Repository 3/3 |
| macrozheng/mall（519 文件） | 613 | 2119 | 1 | 239 接口、76 表；随机 12 接口回源码核对属实 |
| RuoYi-Vue（297 文件） | 299 | 994 | 1 | 146 接口、22 表；抽查 12/12；OpenAPI 导出 131 路径 / 146 操作 |
| Halo（1063 文件，WebFlux） | 684 | 1973 | 67 | 函数式接口 191 个；抽查 12/12；扫描约 5.9 秒 |

自带 fixture 节点/边召回与精确率 15/15、21/21。273 个测试全过，行覆盖 89.3%。

## 已知残余

容错静态解析、不编译、无 classpath：切点只覆盖常见 designator，
反射只跟字面量和单变量追踪，跟不到的如实标注；运行时 Agent 只认
Spring ApplicationContext。动态拼的 SQL 图谱跟不到，`security-scan` 会把
拼接点报出来。多实现全部展示，不替你选。Kotlin
为正则级。OpenAPI 是骨架（响应 schema 不分析）。

## 安装

下载下方 `cinnagraph-1.0.0.jar`（SHA-256 见 `.sha256` 文件），或
`bash ./build.sh` 源码构建。Docker、JBang、Homebrew、SDKMAN! 渠道草稿
在 `docs/distribution.md`，随本版发布后逐个落地。

姊妹项目 cinnaseal——危险工具调用的人工审批与审计。一个朱砂绘图，
一个朱砂落印。

MIT 许可证。

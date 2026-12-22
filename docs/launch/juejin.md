<!-- 草稿，待审，不要直接发布。发布前核对链接与数字，并确认公开仓与 v0.1.0 Release 已上线。 -->

# 改三行代码，到底碰了哪些接口和表？—— Cinnagraph：朱砂绘图，一图看清

审 Spring 的 PR 时总卡在同一个问题：diff 就改了 Service 里三行，
但**影响哪些接口、写了哪些表、发了什么消息**，没人能立刻答上来。

通用代码图谱能给你类和调用边，但它不懂 Spring 的运行时语义：接口到
实现怎么连、MyBatis XML 里哪条语句写哪张表、哪个 Bean 是条件装配、
哪个监听器消费哪个 Topic。于是大家继续靠 grep 和经验猜。

Cinnagraph 就是为这个问题做的：零依赖单 jar（JDK 17+，完全离线，
从不编译或运行你的项目；被扫项目可以用任意 Java 版本），扫一遍
Spring 代码库，画出运行时链路：

```
接口 -> Controller -> Service 接口 -> 实现 -> Mapper -> 表
                                              -> Topic -> 监听器
                                              -> Feign 客户端
```

## 几个命令

**`scan`**：生成 graph.json + 自包含离线 graph.html（类型筛选、节点
详情侧栏、导出 PNG）。`--watch` 改文件自动重扫；`--format mermaid`
贴 GitHub；`--format openapi` 从接口生成 OpenAPI 3.1 骨架。

**`trace "POST /api/orders"`**：方法级全链路。只跟 handler 实际调用
到的表、Topic 和客户端，兄弟方法的表读写不会被展开——这是和类级
图谱最不一样的地方。

**`impact orders`** / **`impact OrderService#createOrder/1`**：反向
影响面，点名方法时精确到重载。改表结构前先跑这个。

**`diff-impact --base origin/main --format markdown`**：把 git diff
映射到受影响的接口、表、Topic、定时任务，给确定性风险分级
（写表路径、接口契约、事务方法、配置变更 → high）。Markdown 直接
贴进 PR 描述；仓库里附了 GitHub Action，报告进 job summary，
可选自动评论 PR。

**`check`**：CI 架构守卫。Controller 直连 Mapper、循环依赖（SCC）、
跨模块违规（按 Maven/Gradle 声明算传递闭包），error 级违规退出码 1。

另外还有 **`mcp`**：给编码 Agent 的 stdio MCP server，六个工具
（影响分析、接口追踪、谁写这张表、谁读这张表、接口清单、图谱统计），
附 Claude Code / Cursor / VS Code / Codex 的配置片段。让 Agent
查图谱，而不是 grep 完自己猜。

## 不确定就明说

推断出来的边带置信度标注，解析不了的给 warning，不静默画错边。
反射、运行时代理、AOP 通知链跟不到，文档里如实写了。多实现全部
展示，不替你选哪个生效。

## 真实项目验证（2026-12-22 实测）

| 项目 | 节点 | 边 | warnings | 抽查 |
|---|---|---|---|---|
| spring-petclinic | 41 | 79 | 0 | 16 接口，Controller 6/6 |
| macrozheng/mall（519 文件） | 613 | 2119 | 1 | 239 接口、76 表，随机 12 接口回源码核对属实 |
| RuoYi-Vue（297 文件） | 299 | 987 | 1 | 146 接口、22 表，抽查 12/12 |
| Halo（1063 文件，WebFlux） | 684 | 1973 | 67 | 函数式接口 191 个，抽查 12/12，扫描约 5.9 秒 |

RuoYi 扫描还顺带导出了合法的 OpenAPI 骨架：131 路径、146 操作、
100 参数。自带 fixture 的节点/边召回与精确率是 15/15、21/21；
测试与覆盖率数字在 README 里，都是实测值。

## 残余也说清楚

容错静态解析、不编译、无 classpath，所以反射和动态代理的调用链
跟不到；Kotlin 是正则级基础识别（标 medium 置信度）；OpenAPI 是
骨架，响应 schema 不分析。这些都在 README 的「如实标注的残余」里。

仓库：https://github.com/Ade-hale/cinnagraph（MIT）
姊妹项目 cinnaseal 做危险工具调用的人工审批与审计——一个朱砂绘图，
一个朱砂落印。

欢迎拿你的项目扫一遍，把画错的边甩给我。

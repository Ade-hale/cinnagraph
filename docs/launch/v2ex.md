<!-- 草稿，待审，不要直接发布。发布前核对链接与数字，并确认公开仓与 v0.1.0 Release 已上线。节点建议：分享创造 / 程序员。 -->

标题：[分享创造] Cinnagraph：改代码前，先看清 Spring 项目到底怎么跑

正文：

审 Spring 的 PR 时总卡在同一个问题：diff 就三行，但到底影响哪些
接口、写了哪些表、发了什么消息，没人能立刻答上来。通用代码图谱
只有类和调用边，不懂接口→实现、MyBatis XML、条件装配、消息监听
这些 Spring 运行时语义。

所以做了 Cinnagraph（朱砂绘图，一图看清）：零依赖单 jar，JDK 17+，
完全离线，不编译不运行你的项目。扫一遍画出链路：

接口 -> Controller -> Service 接口 -> 实现 -> Mapper -> 表/Topic/Feign

几个命令：trace 看接口全链路（方法级，只跟 handler 实际调用到的）；
impact 看反向影响面，精确到重载；diff-impact 把 git diff 映射到受
影响的接口和表，Markdown 贴 PR，附 GitHub Action；check 做 CI 架构
守卫；mcp 给编码 Agent 六个工具，让它查图谱而不是 grep 猜。

不确定的边带置信度标注和 warning，不猜；反射/AOP/动态 SQL 跟不到，
文档如实写了。

真实项目实测（2026-12-22）：petclinic 41 节点 0 warning；
macrozheng/mall 613 节点、239 接口、76 表、1 warning；RuoYi-Vue
299 节点、146 接口、1 warning；Halo（WebFlux）684 节点、191 个
函数式接口，1063 文件扫约 5.9 秒。抽查接口都是 12/12。

仓库：https://github.com/Ade-hale/cinnagraph（MIT）
姊妹项目 cinnaseal 是危险工具调用的人工审批+审计，一个绘图一个落印。

欢迎拿自己的项目扫，画错的边请甩我脸上。

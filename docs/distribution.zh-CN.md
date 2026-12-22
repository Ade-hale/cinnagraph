# 分发渠道

> 状态：仓库已公开（[Ade-hale/cinnagraph](https://github.com/Ade-hale/cinnagraph)），
> GitHub Action（`uses: Ade-hale/cinnagraph@main`）和本地 Docker 构建
> 已经能用。JBang / Homebrew / SDKMAN! 与镜像仓库还是草稿，要等
> `v0.1.0` Release 建好后才生效；`<SHA256>` 之类占位符届时用真实
> 发布产物填写。

统一要求：**JDK 17+**。被扫描的项目可以用任意 Java 版本（扫描是文本
解析，从不编译你的代码）。

## GitHub Action（本仓 `action.yml`）

在 PR 上跑 `diff-impact`，Markdown 报告写进 job summary，可选评论到
PR，可选跑 `check` 架构守卫做门禁。

```yaml
name: cinnagraph
on: pull_request
permissions:
  contents: read
  pull-requests: write   # 仅 comment: "true" 时需要
jobs:
  diff-impact:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v4
        with:
          fetch-depth: 0        # diff-impact 需要 base 的历史
      - uses: Ade-hale/cinnagraph@v0.1.0
        with:
          path: .
          comment: "true"
          check: "true"
          check-rules: "--rule dependency-cycle=warn"
```

输入：`path`、`base-ref`（默认 PR 的 base 分支，否则 `HEAD~1`）、
`comment`、`check`、`check-rules`、`version`（下载的 Release 版本，
默认 `v0.1.0`）、`jar-path`（用本地 jar，fork/自用）、
`java-version`、`setup-java`。逻辑在 `scripts/action-run.sh`，
脱离 Actions 也能用同样的环境变量（`CINNAGRAPH_JAR`、`INPUT_*`）跑。

## Docker（本仓 `Dockerfile`）

多阶段构建、非 root 运行、jar 入口。尚无镜像仓库版本，先本地构建：

```bash
docker build -t cinnagraph .
docker run --rm -v "$PWD:/work" cinnagraph scan /work --out /work/.cinnagraph
docker run --rm -v "$PWD:/work" cinnagraph trace /work "POST /api/orders"
```

2026-12-22 已实测：镜像可构建（310 MB，基础镜像缓存后约 13 秒），
以 uid 10001 运行，镜像内跑通 `--version` / `scan` / `trace`
（示例 15 节点 / 27 边，trace 到 `orders`/`order_items` 表与
`order-created` topic）。构建机是嵌套沙箱：dockerd 能起（vfs 驱动，
overlay2 挂载被拒）但 runc 无法 `setns`（`operation not permitted`，
`--privileged` 也一样），故用 buildah chroot 隔离对同一份 Dockerfile
构建实测，基础镜像为官方 `eclipse-temurin:17-jdk`/`17-jre`。

首发后由 Release 流水线推 GHCR `ghcr.io/ade-hale/cinnagraph:0.1.0`
（及 `:latest`），届时把真实 digest 补到这里。

## JBang catalog（草稿）

Release jar 存在后可直接跑：

```bash
jbang run https://github.com/Ade-hale/cinnagraph/releases/download/v0.1.0/cinnagraph-0.1.0.jar scan .
```

catalog 条目草稿——发布时作为 `jbang-catalog.json` 放公开仓根目录
（这样 `jbang cinnagraph@ade-hale` 可用）：

```json
{
  "aliases": {
    "cinnagraph": {
      "script-ref": "https://github.com/Ade-hale/cinnagraph/releases/download/v0.1.0/cinnagraph-0.1.0.jar",
      "description": "Drawn in cinnabar, clear at a glance — Spring runtime graph, diff-impact and architecture guard",
      "java": "17+"
    }
  }
}
```

## SDKMAN!（草稿）

SDKMAN! 候选由其团队审核接入；首发后提交 candidate，再用 vendor API
发版本。发版请求草稿（`<SHA256>` 用真实 Release 的
`dist/cinnagraph-0.1.0.jar.sha256` 填）：

```bash
curl -X POST \
  -H "Consumer-Key: <SDKMAN_CONSUMER_KEY>" \
  -H "Consumer-Token: <SDKMAN_CONSUMER_TOKEN>" \
  -H "Content-Type: application/json" \
  -d '{
    "candidate": "cinnagraph",
    "version": "0.1.0",
    "url": "https://github.com/Ade-hale/cinnagraph/releases/download/v0.1.0/cinnagraph-0.1.0.zip",
    "platform": "UNIVERSAL"
  }' \
  https://vendors.sdkman.io/release
```

注意：SDKMAN! 需要 jar + 启动脚本的 zip 包，该打包步骤还没做，
提交前必须补上。

## Homebrew（formula 草稿）

先走个人 tap（`Ade-hale/homebrew-tap`）；homebrew-core 有自己的
知名度门槛。`Formula/cinnagraph.rb` 草稿：

```ruby
class Cinnagraph < Formula
  desc "Spring runtime graph, diff-impact and architecture guard"
  homepage "https://github.com/Ade-hale/cinnagraph"
  url "https://github.com/Ade-hale/cinnagraph/releases/download/v0.1.0/cinnagraph-0.1.0.jar"
  sha256 "<SHA256>"
  license "MIT"

  depends_on "openjdk@17"

  def install
    libexec.install "cinnagraph-0.1.0.jar" => "cinnagraph.jar"
    (bin/"cinnagraph").write <<~EOS
      #!/bin/sh
      exec "#{Formula["openjdk@17"].opt_bin}/java" -jar "#{libexec}/cinnagraph.jar" "$@"
    EOS
  end

  test do
    assert_match "cinnagraph 0.1.0", shell_output("#{bin}/cinnagraph --version")
  end
end
```

## 发布激活清单

1. 建公开仓、推送、确认 CI（JDK 17/21）绿。
2. `./package.sh`，建 `v0.1.0` GitHub Release，上传
   `dist/cinnagraph-0.1.0.jar` + `.sha256`。
3. 在真实 PR 上端到端验证 Action（summary + 评论 + check）。
4. 构建并推送 GHCR 镜像，digest 记回本文。
5. 落 `jbang-catalog.json`，测 `jbang cinnagraph@ade-hale --version`。
6. Homebrew formula 填 `<SHA256>`，发布 tap，`brew test`。
7. SDKMAN!：先补 zip 打包，再提交 candidate。

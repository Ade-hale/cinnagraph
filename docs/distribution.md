# Distribution

> Status: **drafts, not yet published.** Cinnagraph is being polished
> locally before its public release. Everything below that references a
> GitHub repository, a release asset, a container registry or a package
> catalog takes effect only after the public repository
> (`Ade-hale/cinnagraph`) and the `v0.1.0` release exist. Placeholders
> like `<SHA256>` must be filled from the real release artifacts —
> nothing here should be read as "already available".

Requirements everywhere: **JDK 17+**. The projects Cinnagraph scans may
use any Java version (scanning is textual; it never compiles your code).

## GitHub Action (in this repo: `action.yml`)

Runs `diff-impact` on a pull request, writes the Markdown report to the
job summary, optionally comments it on the PR, and optionally runs the
`check` architecture guard as a gate.

```yaml
name: cinnagraph
on: pull_request
permissions:
  contents: read
  pull-requests: write   # only needed when comment: "true"
jobs:
  diff-impact:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v4
        with:
          fetch-depth: 0        # diff-impact needs the base ref history
      - uses: Ade-hale/cinnagraph@v0.1.0
        with:
          path: .
          comment: "true"
          check: "true"
          check-rules: "--rule dependency-cycle=warn"
```

Inputs: `path`, `base-ref` (default: PR base branch, else `HEAD~1`),
`comment`, `check`, `check-rules`, `version` (release to download,
default `v0.1.0`), `jar-path` (use a local jar instead — forks and
dogfooding), `java-version`, `setup-java`. The logic lives in
`scripts/action-run.sh` and can be run outside Actions with the same
environment variables (`CINNAGRAPH_JAR`, `INPUT_*`).

## Docker (in this repo: `Dockerfile`)

Multi-stage build, non-root runtime user, jar entrypoint. No registry
image exists yet — build locally:

```bash
docker build -t cinnagraph .
docker run --rm -v "$PWD:/work" cinnagraph scan /work --out /work/.cinnagraph
docker run --rm -v "$PWD:/work" cinnagraph trace /work "POST /api/orders"
```

Verified 2026-12-22: image builds (310 MB, ~13 s with base images
cached), runs as uid 10001, `--version` / `scan` / `trace` exercised
inside the image (example: 15 nodes / 27 edges, trace reaches the
`orders`/`order_items` tables and the `order-created` topic). The build
host was a nested sandbox where dockerd starts (vfs driver; overlay2
mount is refused) but runc cannot `setns` (`operation not permitted`,
also with `--privileged`), so the build/run used buildah with chroot
isolation against the same Dockerfile and the official
`eclipse-temurin:17-jdk`/`17-jre` base images.

After the first release, publish to GHCR as
`ghcr.io/ade-hale/cinnagraph:0.1.0` (and `:latest`) from the release
workflow; update this section with the real digest at that point.

## JBang catalog (draft)

JBang can run the release jar directly once it exists:

```bash
jbang run https://github.com/Ade-hale/cinnagraph/releases/download/v0.1.0/cinnagraph-0.1.0.jar scan .
```

Catalog entry draft — to land as `jbang-catalog.json` in the public
repository root at release time (so `jbang cinnagraph@ade-hale` works):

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

## SDKMAN! (draft)

SDKMAN! candidates are onboarded by the SDKMAN! team; after the first
release, submit the candidate and announce versions via their vendor
API. Draft announcement payload (fill `<SHA256>` from
`dist/cinnagraph-0.1.0.jar.sha256` of the real release):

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

Note: SDKMAN! expects a zip with the jar plus a launcher script; that
packaging step is not built yet and must be added before submitting.

## Homebrew (draft formula)

For a personal tap (`Ade-hale/homebrew-tap`) first; homebrew-core has
its own notability bar. Draft `Formula/cinnagraph.rb`:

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

## Release activation checklist

1. Create the public repository, push, confirm CI (JDK 17/21) is green.
2. `./package.sh`, create the `v0.1.0` GitHub Release, upload
   `dist/cinnagraph-0.1.0.jar` + `.sha256`.
3. Verify the Action end-to-end on a real PR (summary + comment + check).
4. Build and push the GHCR image; record the digest here.
5. Land `jbang-catalog.json`; test `jbang cinnagraph@ade-hale --version`.
6. Fill `<SHA256>` in the Homebrew formula, publish the tap, `brew test`.
7. SDKMAN!: add zip packaging, then submit the candidate.

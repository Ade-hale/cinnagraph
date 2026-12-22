# Contributing

Thanks for helping. A few ground rules keep this tool trustworthy:

- **Honesty over coverage.** If the scanner cannot resolve something, it must
  say so (confidence `medium`/`low` + a warning), never guess silently.
- **Every parser change ships a regression test** in
  `src/test/java/dev/cinnagraph/Tests.java`, including the boundary case that
  motivated it (empty, ambiguous, malformed, cyclic...).
- **Zero runtime dependencies** is a feature: single jar, offline, JDK 17+.
  Please do not add dependencies without discussing first.
- Run `./test.sh` before sending a PR; CI runs JDK 17 and 21.

Bug reports are most useful with a minimal project (or a few files) that
reproduces the wrong graph, plus the `graph.json` warnings you saw.

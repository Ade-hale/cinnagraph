# MCP client setup

Cinnagraph serves six tools over stdio MCP: `impact_of_change`,
`trace_endpoint`, `find_table_writers`, `find_table_readers`,
`list_endpoints`, `graph_stats`. Replace `/path/to/cinnagraph.jar` with the
jar's absolute path and `/path/to/project` with your Spring project's root
(the graph is scanned once at server start; restart the server after large
refactors). JDK 17+ must be on PATH as `java`, or use the full java path as
`command`.

When an agent should call which tool: see [../SKILL.md](../SKILL.md).

## Claude Code

Project root `.mcp.json` (shared with the team via git), or
`claude mcp add cinnagraph -- java -jar /path/to/cinnagraph.jar mcp /path/to/project`:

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

## Cursor

`.cursor/mcp.json` in the project (or `~/.cursor/mcp.json` globally):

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

## VS Code

`.vscode/mcp.json` in the workspace (note: VS Code uses `servers`, not
`mcpServers`):

```json
{
  "servers": {
    "cinnagraph": {
      "type": "stdio",
      "command": "java",
      "args": ["-jar", "/path/to/cinnagraph.jar", "mcp", "/path/to/project"]
    }
  }
}
```

## Codex

`~/.codex/config.toml`:

```toml
[mcp_servers.cinnagraph]
command = "java"
args = ["-jar", "/path/to/cinnagraph.jar", "mcp", "/path/to/project"]
```

## Any other MCP client

Stdio transport, command `java`, args
`["-jar", "/path/to/cinnagraph.jar", "mcp", "/path/to/project"]`.
Add `"--exclude", "<dir>"` pairs to the args to skip generated or vendored
directories.

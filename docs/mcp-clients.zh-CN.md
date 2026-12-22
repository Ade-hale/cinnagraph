# MCP 客户端接入

Cinnagraph 通过 stdio MCP 提供六个工具：`impact_of_change`、
`trace_endpoint`、`find_table_writers`、`find_table_readers`、
`list_endpoints`、`graph_stats`。把 `/path/to/cinnagraph.jar` 换成 jar 的
绝对路径，`/path/to/project` 换成你的 Spring 项目根目录（图谱在服务启动
时扫一次；大重构后重启服务）。`java` 需在 PATH 中且为 JDK 17+，或把
`command` 写成 java 的完整路径。

Agent 何时调用哪个工具：见 [../SKILL.md](../SKILL.md)。

## Claude Code

项目根目录 `.mcp.json`（可随 git 与团队共享），或
`claude mcp add cinnagraph -- java -jar /path/to/cinnagraph.jar mcp /path/to/project`：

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

项目内 `.cursor/mcp.json`（或全局 `~/.cursor/mcp.json`）：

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

工作区 `.vscode/mcp.json`（注意 VS Code 用 `servers`，不是 `mcpServers`）：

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

`~/.codex/config.toml`：

```toml
[mcp_servers.cinnagraph]
command = "java"
args = ["-jar", "/path/to/cinnagraph.jar", "mcp", "/path/to/project"]
```

## 其他 MCP 客户端

stdio 传输，command 为 `java`，args 为
`["-jar", "/path/to/cinnagraph.jar", "mcp", "/path/to/project"]`。
要跳过生成代码或第三方目录，在 args 里追加 `"--exclude", "<目录>"`。

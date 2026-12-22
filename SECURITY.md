# Security

Cinnagraph reads source files locally and writes `graph.json` / `graph.html`.
It makes no network calls and executes no project code.

- Treat generated graphs as source-derived data: they contain class names,
  routes, table names and file paths from your codebase. Do not publish them
  for private projects without review.
- The MCP server is a local stdio process; only connect agents you trust.

To report a vulnerability, please open a private security advisory on the
repository once it is public, or contact the maintainer directly.

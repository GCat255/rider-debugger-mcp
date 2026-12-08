# Rider Debugger Bridge & CLI (`rider-dbg`)

> **Upstream Attribution**: Forked from [hechtcarmel/jetbrains-debugger-mcp-plugin](https://github.com/hechtcarmel/jetbrains-debugger-mcp-plugin) (Copyright (c) 2025 Carmel Hecht, [MIT License](LICENSE)), refactored into a standalone **JDK `HttpServer` Bridge + zero-dependency Node.js CLI** without MCP SDK / Ktor runtime overhead.

<!-- Plugin description -->
**Rider Debugger Bridge** exposes JetBrains Rider's XDebugger over a lightweight local HTTP bridge (`http://127.0.0.1:29202`) for the `rider-dbg` CLI. Forked from [hechtcarmel/jetbrains-debugger-mcp-plugin](https://github.com/hechtcarmel/jetbrains-debugger-mcp-plugin) (MIT License).
<!-- Plugin description end -->

## Architecture

- **Rider Plugin (`src/`)**: Pure JDK `com.sun.net.httpserver.HttpServer` embedded inside Rider (no MCP SDK, no Ktor), exposing `/health`, `/tools`, and `/call/{tool}` with loopback-only `Origin` protection and an IDE tool window for history & safety settings.
- **Node.js CLI (`cli/`)**: Zero-dependency ESM CLI (`rider-dbg`) driving all 27 debugger capabilities with compact text or `--json` output, Windows drive-letter path support (`C:\...\File.cs:42`), and default non-suspending logpoints (`--log` -> `suspend_policy=none`).
- **Agent Skill (`skill/SKILL.md`)**: Minimal token guidance for AI coding agents.

## Build & Install (Rider 2026.1.2)

Requires JDK 21+ (works directly with Rider's bundled JBR 25) and Node.js 18+:

```powershell
$env:JAVA_HOME = 'C:\MyApp-Pero\JetBrains Rider 2026.1.2\jbr'
.\gradlew.bat test buildPlugin
```

Then install the generated zip from `build/distributions/` in Rider via:
`Settings | Plugins | ⚙️ | Install Plugin from Disk...`

## CLI Usage

```bash
# Link globally (optional)
cd cli && npm link

# Verify Rider bridge is running (default port 29202)
rider-dbg ping

# Non-suspending logpoint (recommended for Unity to avoid freezing main thread)
rider-dbg bp set "C:\MyApp-Pero\UnityProjects\musedash2\Assets\Scripts\Player.cs:42" --log "hp={hp}"
rider-dbg console --lines 100

# Conditional breakpoint & inspection
rider-dbg bp set "C:\path\Foo.cs:88" --cond "count > 10"
rider-dbg wait --timeout 20
rider-dbg status
rider-dbg eval "items.Count"
rider-dbg resume
rider-dbg bp rm Foo.cs:88
```

## HTTP Endpoints

- `GET /health`: Bridge status, IDE name, port, open projects.
- `GET /tools`: Registered tools and input schemas.
- `POST /call/{toolName}`: Execute a tool with JSON object arguments.

## License

Licensed under the MIT License - see [LICENSE](LICENSE).

# Rider Debugger Bridge & CLI (`rider-dbg`)

把 JetBrains Rider 的调试能力（断点、非挂起日志点、调用栈、变量与 C# 表达式求值）通过本地轻量 HTTP 调试桥和零依赖 `rider-dbg` CLI 暴露给终端与 AI Coding Agent，无需常驻任何 MCP Server（**0 常驻 Token**）。

> **上游来源致谢**：本项目 Fork 自 [hechtcarmel/jetbrains-debugger-mcp-plugin](https://github.com/hechtcarmel/jetbrains-debugger-mcp-plugin)（Copyright (c) 2025 Carmel Hecht，[MIT License](LICENSE)），并在此基础上重构为纯 JDK `HttpServer` Bridge + 独立 Node.js CLI。

<!-- Plugin description -->
**Rider Debugger Bridge** exposes JetBrains Rider's XDebugger over a lightweight local HTTP bridge (`http://127.0.0.1:29202`) for the `rider-dbg` CLI. Forked from [hechtcarmel/jetbrains-debugger-mcp-plugin](https://github.com/hechtcarmel/jetbrains-debugger-mcp-plugin) (MIT License).
<!-- Plugin description end -->

---

## 环境要求

- **JetBrains Rider**：2025.2 及以上版本（已在 Rider 2026.1.2 实测验证）
- **JDK**：21 及以上（可直接复用 Rider 安装目录下的内置 `jbr`，无需单独安装）
- **Node.js**：18 及以上（仅运行 `rider-dbg` CLI 与 CLI 单测需要，零第三方 npm 依赖）

---

## 快速开始（4 步完成接入）

### 1. 安装 Rider 插件

- **方式 A（推荐，支持自动更新）**：
  1. 打开 Rider：<kbd>Settings</kbd> > <kbd>Plugins</kbd> > <kbd>⚙️</kbd> > <kbd>Manage Plugin Repositories...</kbd>
  2. 添加自定义插件源：`https://gcat255.github.io/rider-debugger-mcp/updatePlugins.xml`
  3. 切回 Marketplace 页签搜索 **Rider Debugger Bridge**，点击安装并重启 Rider。

- **方式 B（直接下载离线包，无需本地编译）**：
  1. 从 [GitHub Releases](https://github.com/GCat255/rider-debugger-mcp/releases/latest) 下载 `rider-debugger-mcp-<version>.zip`（或运行 `gh release download -R GCat255/rider-debugger-mcp -p '*.zip'`）。
  2. 打开 Rider：<kbd>Settings</kbd> > <kbd>Plugins</kbd> > <kbd>⚙️</kbd> > <kbd>Install Plugin from Disk...</kbd>，选择下载的 `.zip` 文件并重启 Rider。

- **方式 C（可选：从源码本地构建）**：
  在仓库根目录使用 JDK 21 执行构建（默认按 `gradle.properties` 中的 `platformVersion` 下载 SDK；若本地 Rider 为 2025.2–2026.1 且内置 JBR ≤ 24，也可通过 `-PlocalIdePath` 指定本地安装目录）：

  ```powershell
  $env:JAVA_HOME = 'C:\Path\To\jdk-21'
  .\gradlew.bat buildPlugin
  ```

  打包产物位于 `build/distributions/rider-debugger-mcp-<version>.zip`。

安装完成后打开任意工程，查看 Rider 底部工具窗 **Rider Debugger Bridge**，状态显示为 `Bridge Running`（默认地址 `http://127.0.0.1:29202`）即表示插件启动成功。

### 2. 全局挂载 `rider-dbg` CLI

```powershell
cd cli
npm link
```

运行连通性检查：

```powershell
rider-dbg ping
```

预期输出包含 `OK Rider Debugger Bridge`、服务端口 `29202`、已加载工具数（27 个）以及当前 Rider 中打开的工程列表。

### 3. 接入 AI Agent（AGY 等）

无需配置任何 MCP Server，只需把 `skill/SKILL.md` 安装到全局技能目录，新会话即可自动按需调用 `rider-dbg`：

```powershell
New-Item -ItemType Directory -Path "$HOME\.agents\skills\rider-debugger" -Force | Out-Null
Copy-Item ".\skill\SKILL.md" "$HOME\.agents\skills\rider-debugger\SKILL.md" -Force
```

### 4. 多工程与环境变量配置

当 Rider 同时打开多个工程时，调试命令必须指定目标工程，支持以下三种方式（优先级从高到低）：

1. 命令行全局参数：`rider-dbg --project "C:/Path/To/YourProject" <command>`
2. 环境变量：`RIDER_DBG_PROJECT`
3. 连接覆盖环境变量：`RIDER_DBG_HOST`（默认 `127.0.0.1`）、`RIDER_DBG_PORT`（默认 `29202`）

---

## Unity / Rider 典型调试流程

在调试 Unity（或任何 GUI/主线程敏感进程）之前，先在 Rider 中点击 **Attach to Unity Editor**（或直接以 Debug 模式启动运行配置），然后按以下两种模式排查。

### 流程 A：非挂起日志点（Tracepoint，Unity 调试首选）

使用 `--log` 时，`rider-dbg` 会默认设置 `suspend_policy=none`，命中代码行时仅打印求值结果而不暂停程序，避免 Unity 主线程被冻住导致 `unity-playtest` 或 `unityMCP` 超时。在 `Attach to Unity Editor` 模式下，`console` 会自动回退读取 `unity-playtest /console` 获取 Unity Console 输出；另外注意 Rider 将 `--log` 按 C# 表达式求值，纯文本应传 `'"hit"'`，插值应传 `$"hp={hp}"`。

```powershell
# 1. 设置非挂起日志点（支持 Windows 盘符路径）
rider-dbg --project "C:/Path/To/YourProject" bp set "C:\Path\To\YourProject\Assets\Scripts\Player.cs:42" --log '$"hp={hp}, state={currentState}"'

# 2. 触发游戏逻辑后，读取调试控制台输出（Unity Attach 下自动回退读 unity-playtest）
rider-dbg --project "C:/Path/To/YourProject" console --lines 100

# 3. 排查完毕后移除日志点
rider-dbg --project "C:/Path/To/YourProject" bp rm "Player.cs:42"
```

### 流程 B：条件断点与现场排查

需要查看局部变量、完整调用栈或动态修改变量时，使用条件断点并尽快恢复执行：

```powershell
# 1. 下条件断点
rider-dbg --project "C:/Path/To/YourProject" bp set "C:\Path\To\YourProject\Assets\Scripts\Player.cs:88" --cond "hp <= 0"

# 2. 触发逻辑并等待命中（最长等待 20 秒）
rider-dbg --project "C:/Path/To/YourProject" wait --timeout 20

# 3. 一次获取当前位置、局部变量、调用栈与源码上下文
rider-dbg --project "C:/Path/To/YourProject" status

# 4. 按需补充查看变量、切换栈帧或执行 C# 表达式求值
rider-dbg --project "C:/Path/To/YourProject" vars
rider-dbg --project "C:/Path/To/YourProject" eval "inventory.Items.Count"
rider-dbg --project "C:/Path/To/YourProject" step over

# 5. 排查结束后立刻恢复主线程
rider-dbg --project "C:/Path/To/YourProject" resume
```

---

## CLI 命令与 HTTP 接口速查

### 全局参数

| 参数 | 说明 | 默认值 |
|---|---|---|
| `--host <host>` | HTTP Bridge 主机地址 | `127.0.0.1`（或 `RIDER_DBG_HOST`） |
| `--port <port>` | HTTP Bridge 监听端口 | `29202`（或 `RIDER_DBG_PORT`） |
| `--project <path>` | 目标工程根目录（多工程必传） | 读取 `RIDER_DBG_PROJECT` |
| `--session <id>` | 指定调试会话 ID | 自动使用当前或唯一活跃会话 |
| `--http-timeout <ms>` | HTTP 请求超时毫秒数 | `15000` |
| `--json` | 输出原始 JSON 响应 | 关闭（紧凑文本格式） |

### 常用子命令

| 分类 | 命令 | 说明 |
|---|---|---|
| **服务检查** | `ping` / `health` | 检查 Bridge 在线状态、端口与打开工程 |
| | `tools` | 列出所有工具及其启用状态 |
| **运行与会话** | `configs` | 列出所有 Run/Debug 配置 |
| | `run <name> [--mode debug\|run]` | 启动指定配置 |
| | `run-sessions` / `run-stop <id>` / `run-console <id>` | 查看、停止普通 Run 会话或读控制台 |
| | `sessions` / `start <config>` / `stop` | 列出、启动或停止调试会话 |
| **断点管理** | `bp list [--file <substr>]` | 列出全部或指定文件子串的断点（含真实验证状态） |
| | `bp set <file>:<line> [--cond <expr>] [--log <msg>] [--suspend all\|thread\|none] [--temp] [--sync] [--resume-play]` | 新增行断点/日志点（`--sync` 可先刷齐 Unity 热重载 PDB） |
| | `bp rm <id\|file:line>` | 按断点 ID 或 `文件:行号` 删除断点 |
| | `bp rebind [--file <path>]` / `bp sync [--resume-play] [--timeout 180]` | 刷新文件并重绑断点 / 一键重编译 Unity PDB 后重绑 |
| **执行控制** | `wait [--timeout <sec>] [--bp <ids>]` | 事件驱动等待断点/暂停命中 |
| | `resume` / `pause` | 继续运行或暂停会话 |
| | `step <over\|into\|out>` / `run-to <file>:<line>` | 单步步过/步入/步出或运行到指定行 |
| **现场检查** | `status [--frames N] [--context N] [--no-vars] [--no-source]` | 一次性返回当前暂停态全量现场 |
| | `stack [--max N]` / `frame <index>` / `threads` | 查看调用栈、切换栈帧、查看线程 |
| | `vars [--frame N]` / `set-var <name> <value>` | 读取栈帧变量或修改当前帧变量 |
| | `eval <expression> [--frame N]` | 在目标栈帧上下文求值表达式 |
| | `source [file:line] [--before N] [--after N]` | 读取源码上下文 |
| | `console [--lines N] [--offset N] [--max-chars N]` | 分页读取调试控制台输出 |
| **底层直通** | `call <toolName> [jsonArgs]` | 直接透传 JSON 参数调用任意后端工具 |

### HTTP Bridge 端点

- `GET /health`：返回 Bridge 状态、IDE 名称、端口、工具总数与已打开工程列表。
- `GET /tools`：返回所有注册工具的 `name`、`description`、`enabled` 与 `inputSchema`。
- `POST /call/{toolName}`：以 JSON 对象作为参数调用指定工具（或 `POST /call` 传入 `{"tool":"...","args":{...}}`）。

---

## 安全边界与常见问题

### 安全配置建议

- **保持本机监听**：默认仅绑定 `127.0.0.1`；不要在不可信网络环境下改绑 `0.0.0.0`。插件内置 loopback `Origin` 校验，拦截非本机浏览器页面的跨站调用。
- **表达式求值权限**：`evaluate_expression`、`set_variable` 与断点条件可直接在被调试进程执行代码。可在 <kbd>Settings</kbd> > <kbd>Tools</kbd> > <kbd>Rider Debugger Bridge</kbd> 中配置安全模式（`Unrestricted` / `Default blocklist` / `Read-only`）、自定义正则拦截规则及单独禁用指定工具。

### 常见排查

- **提示 `Multiple projects are open`**：Rider 同时打开了多个工程，追加 `--project "<工程路径>"` 或设置 `RIDER_DBG_PROJECT`。
- **提示 `Cannot connect to Rider Debugger Bridge`**：确认 Rider 已开启且插件已安装启用，或检查工具窗中实际监听端口是否被更改（可用 `--port` 或 `RIDER_DBG_PORT` 匹配）。
- **Unity 请求超时**：检查是否命中断点后未执行 `resume`，导致 Unity 主线程长时间处于暂停状态。

### 运行本地测试

```powershell
# 运行 CLI 单元测试（Node 内置 Mock Bridge）
npm --prefix cli test

# 运行插件端纯单元测试（自动跳过依赖无 Solution 夹具的 IDEA 平台用例）
$env:JAVA_HOME = 'C:\Path\To\JetBrains Rider\jbr'
.\gradlew.bat test -PlocalIdePath="C:\Path\To\JetBrains Rider"
```

---

## License

本项目遵循 [MIT License](LICENSE)，保留原上游版权声明（`Copyright (c) 2025 Carmel Hecht`）。

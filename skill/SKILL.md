---
name: rider-debugger
description: Use when debugging C# / Unity or .NET code in JetBrains Rider via the `rider-dbg` CLI (`ping`, `bp set/list/rm`, `wait`, `status`, `vars`, `eval`, `step`, `resume`, `console`).
---

# Rider Debugger CLI (`rider-dbg`)

控制本地 JetBrains Rider 调试器（默认监听 `http://127.0.0.1:29202`）。

## 运行方式

```bash
node <repo>/cli/bin/rider-dbg.mjs <command> [args]
# 若已全局 npm link：rider-dbg <command> [args]
```

常用环境变量：`RIDER_DBG_PORT`（默认 `29202`）、`RIDER_DBG_PROJECT`（多工程时指定）、`UNITY_PLAYTEST_URL`（默认 `http://127.0.0.1:13100`）、`RIDER_DBG_AUTO_SYNC_HOTRELOAD=1`（检测到热更失步时自动同步重编译）。

## Unity 调试重要原则（防主线程死锁 & 热重载同步）

- **首选非挂起日志点（Tracepoint）**：用 `bp set <file>:<line> --log '$"val={expr}"'`（默认自动带 `--suspend none`）。注意 Rider 会将 `--log` 按 C# 表达式求值：纯文本需加引号如 `--log '"hit"'`，插值表达式需加 `$` 如 `--log '$"hp={hp}"'`。**不要轻易暂停 Unity 主线程**——一旦挂起主线程，`unity-playtest` / `unityMCP` 都会阻塞超时。
- **读取日志输出**：`rider-dbg console` 在 `Attach to Unity Editor` 会话下（Rider 禁用了 IDE 文本控制台）会自动回退读取 `unity-playtest /console` 返回 Unity Console 输出。
- **遇到 Pero Hot Reload 热更后断点失效**：热重载会将方法体替换为内存中无 PDB 的动态补丁并跳过 Unity 编译，若 `bp set` 提示 `[WARN]` 或 `[UNVERIFIED]`，加 `--sync`（或先执行 `rider-dbg bp sync --resume-play`）即可触发 Unity 重编译刷齐 PDB 并自动重绑 Rider 全部断点（默认超时 `180s`，大型项目可用 `--timeout` 调整）。
- **需要真断点时**：设断点 -> 触发操作（异步）-> `wait --timeout 15` -> 一次 `status` 或 `vars`/`eval` 拿齐状态 -> 排查后立刻 `resume` 恢复 Unity 主线程。

## 高频命令速查

| 目的 | 命令 |
|---|---|
| 检查连接与工程 | `rider-dbg ping` |
| 列出现有调试会话 | `rider-dbg sessions` |
| 设置不挂起日志点 | `rider-dbg bp set "C:\path\Foo.cs:42" --log '$"hp={hp}"'` |
| 热更后设断点并自动刷 PDB | `rider-dbg bp set "C:\path\Foo.cs:42" --sync --resume-play` |
| 刷齐 Unity PDB 并重绑断点 | `rider-dbg bp sync --resume-play [--timeout 180]` |
| 仅刷新 Rider 文件并重绑断点 | `rider-dbg bp rebind` |
| 设置条件断点 | `rider-dbg bp set "C:\path\Foo.cs:42" --cond "hp < 10"` |
| 移除断点 | `rider-dbg bp rm Foo.cs:42` 或 `rider-dbg bp rm <id>` |
| 等待命中断点 | `rider-dbg wait --timeout 20` |
| 一次看全量状态 | `rider-dbg status`（位置 + 变量 + 调用栈 + 源码） |
| 仅看变量/求值 | `rider-dbg vars` / `rider-dbg eval "items.Count"` |
| 单步/继续 | `rider-dbg step over\|into\|out` / `rider-dbg resume` |
| 读取调试输出 | `rider-dbg console --lines 100` |
| 原始 JSON 输出 | 任意命令加 `--json` |

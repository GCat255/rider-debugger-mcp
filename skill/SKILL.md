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

常用环境变量：`RIDER_DBG_PORT`（默认 `29202`）、`RIDER_DBG_PROJECT`（多工程时指定）。

## Unity 调试重要原则（防主线程死锁）

- **首选非挂起日志点（Tracepoint）**：用 `bp set <file>:<line> --log "val={expr}"`（默认自动带 `--suspend none`），再用 `console` 读取输出。**不要轻易暂停 Unity 主线程**——一旦挂起主线程，`unity-playtest` / `unityMCP` 都会阻塞超时。
- **需要真断点时**：设断点 -> 触发操作（异步）-> `wait --timeout 15` -> 一次 `status` 或 `vars`/`eval` 拿齐状态 -> 排查后立刻 `resume` 恢复 Unity 主线程。

## 高频命令速查

| 目的 | 命令 |
|---|---|
| 检查连接与工程 | `rider-dbg ping` |
| 列出现有调试会话 | `rider-dbg sessions` |
| 设置不挂起日志点 | `rider-dbg bp set "C:\path\Foo.cs:42" --log "hp={hp}"` |
| 设置条件断点 | `rider-dbg bp set "C:\path\Foo.cs:42" --cond "hp < 10"` |
| 移除断点 | `rider-dbg bp rm Foo.cs:42` 或 `rider-dbg bp rm <id>` |
| 等待命中断点 | `rider-dbg wait --timeout 20` |
| 一次看全量状态 | `rider-dbg status`（位置 + 变量 + 调用栈 + 源码） |
| 仅看变量/求值 | `rider-dbg vars` / `rider-dbg eval "items.Count"` |
| 单步/继续 | `rider-dbg step over\|into\|out` / `rider-dbg resume` |
| 读取调试输出 | `rider-dbg console --lines 100` |
| 原始 JSON 输出 | 任意命令加 `--json` |

import { BridgeClientError } from './client.mjs';
import { formatCompactResult, formatHealth, formatToolsList, parseToolPayload } from './format.mjs';
import {
    DEFAULT_SYNC_TIMEOUT_SEC,
    fetchUnityPlaytestConsole,
    inspectHotReloadForFile,
    resolvePlaytestUrl,
    syncHotReloadAndWait,
} from './hotreload.mjs';

const GLOBAL_VALUE_FLAGS = new Map([
    ['--host', 'host'],
    ['--port', 'port'],
    ['--project', 'project'],
    ['--session', 'session'],
    ['--http-timeout', 'httpTimeoutMs'],
    ['--playtest-url', 'playtestUrl'],
]);

export const HELP_TEXT = `rider-dbg - CLI for Rider Debugger Bridge

Usage:
  rider-dbg [global options] <command> [args]

Global Options:
  --host <host>          Bridge host (default: 127.0.0.1 or RIDER_DBG_HOST)
  --port <port>          Bridge port (default: 29202 or RIDER_DBG_PORT)
  --project <path>       Target project root path (required when multiple projects open)
  --session <id>         Debug session ID (uses active/single session if omitted)
  --http-timeout <ms>    HTTP request timeout in ms (default: 15000)
  --playtest-url <url>   Unity Playtest bridge URL (default: http://127.0.0.1:13100)
  --json                 Print raw JSON output
  -h, --help             Show this help

Commands:
  ping | health                          Check Rider Bridge health and open projects
  tools                                  List exposed bridge tools
  configs                                List Run/Debug configurations
  run <name> [--mode debug|run]          Execute a Run/Debug configuration
  run-sessions                           List active/recent Run sessions
  run-stop <id>                          Stop a Run session
  run-console <id> [--lines N] [--offset N]
  sessions                               List active debug sessions
  start <configName>                     Start a debug session
  stop                                   Stop debug session
  status [--frames N] [--context N] [--no-vars] [--no-source]
  console [--lines N] [--offset N] [--max-chars N]
  bp list [--file <substr>]              List breakpoints
  bp set <file>:<line> [--cond <expr>] [--log <msg>] [--suspend all|thread|none] [--temp] [--disabled] [--sync] [--resume-play] [--timeout <sec>] [--no-hotreload-check]
  bp rm <id|file:line>                   Remove breakpoint by ID or file:line
  bp rebind [--file <path>]              Refresh disk files & rebind enabled line breakpoints
  bp sync [--file <path>] [--resume-play] [--timeout <sec>]  Recompile Unity hot-reload PDBs & rebind all breakpoints (default timeout 180s)
  wait [--timeout <sec>] [--bp <ids>]    Wait until debug session pauses (default 30s)
  resume | pause                         Resume or pause execution
  step <over|into|out>                   Step execution
  run-to <file>:<line>                   Run to file:line
  stack [--max N]                        Get stack trace
  frame <index>                          Select stack frame
  threads                                List threads
  vars [--frame N]                       List variables in frame
  set-var <name> <value>                 Modify variable in current frame
  eval <expression> [--frame N]          Evaluate expression in frame
  source [file:line] [--before N] [--after N]
  call <toolName> [jsonArgs]             Invoke raw bridge tool directly
`;

export function splitFileLine(target) {
    const value = String(target ?? '');
    const lastColon = value.lastIndexOf(':');
    if (lastColon <= 0 || lastColon === value.length - 1) {
        throw new BridgeClientError(`Expected <file>:<line>, got: ${value}`);
    }
    const file = value.slice(0, lastColon);
    const lineStr = value.slice(lastColon + 1);
    if (!/^\d+$/.test(lineStr)) {
        throw new BridgeClientError(`Invalid line number in "${value}"`);
    }
    const line = Number.parseInt(lineStr, 10);
    if (line < 1) {
        throw new BridgeClientError(`Line number must be >= 1 in "${value}"`);
    }
    return { file, line };
}

export function extractGlobalArgs(argv) {
    const globals = { json: false, help: false };
    const rest = [];
    for (let i = 0; i < argv.length; i++) {
        const arg = argv[i];
        if (arg === '--json') {
            globals.json = true;
        } else if (arg === '-h' || arg === '--help') {
            globals.help = true;
        } else if (GLOBAL_VALUE_FLAGS.has(arg)) {
            if (i + 1 >= argv.length) {
                throw new BridgeClientError(`Missing value for ${arg}`);
            }
            const key = GLOBAL_VALUE_FLAGS.get(arg);
            const val = argv[++i];
            globals[key] = key === 'httpTimeoutMs' ? Number.parseInt(val, 10) : val;
        } else {
            rest.push(arg);
        }
    }
    return { globals, rest };
}

function parseSubOptions(tokens, { valueFlags = [], boolFlags = [] } = {}) {
    const valueSet = new Set(valueFlags);
    const boolSet = new Set(boolFlags);
    const positionals = [];
    const flags = {};
    for (let i = 0; i < tokens.length; i++) {
        const tok = tokens[i];
        if (valueSet.has(tok)) {
            if (i + 1 >= tokens.length) {
                throw new BridgeClientError(`Missing value for ${tok}`);
            }
            flags[tok] = tokens[++i];
        } else if (boolSet.has(tok)) {
            flags[tok] = true;
        } else if (tok.startsWith('--')) {
            throw new BridgeClientError(`Unknown option: ${tok}`);
        } else {
            positionals.push(tok);
        }
    }
    return { positionals, flags };
}

function parseOptionalInt(value, flagName) {
    if (value === undefined) return undefined;
    if (!/^-?\d+$/.test(String(value))) {
        throw new BridgeClientError(`Expected integer for ${flagName}, got: ${value}`);
    }
    return Number.parseInt(value, 10);
}

function withSession(args, globals) {
    if (globals.session && args.session_id === undefined) {
        return { ...args, session_id: globals.session };
    }
    return args;
}

function normalizePathMatch(filePath) {
    return String(filePath || '').replace(/^file:\/+/, '').replace(/\\/g, '/').toLowerCase();
}

export async function dispatchCommand(client, globals, tokens) {
    if (globals.help || tokens.length === 0) {
        return { text: HELP_TEXT, raw: { help: true } };
    }

    const [cmd, ...tail] = tokens;

    if (cmd === 'ping' || cmd === 'health') {
        const data = await client.health();
        return { text: globals.json ? JSON.stringify(data, null, 2) : formatHealth(data), raw: data };
    }

    if (cmd === 'tools') {
        const data = await client.listTools();
        return { text: globals.json ? JSON.stringify(data, null, 2) : formatToolsList(data), raw: data };
    }

    if (cmd === 'configs') {
        const res = await client.callTool('list_run_configurations', {});
        return renderTool('configs', res, globals);
    }

    if (cmd === 'run') {
        const { positionals, flags } = parseSubOptions(tail, { valueFlags: ['--mode'] });
        const name = positionals[0];
        if (!name) throw new BridgeClientError('Usage: rider-dbg run <name> [--mode debug|run]');
        const args = { name };
        if (flags['--mode']) args.mode = flags['--mode'];
        return renderTool('run', await client.callTool('execute_run_configuration', args), globals);
    }

    if (cmd === 'run-sessions') {
        return renderTool('run-sessions', await client.callTool('list_run_sessions', {}), globals);
    }

    if (cmd === 'run-stop') {
        const id = tail[0];
        if (!id) throw new BridgeClientError('Usage: rider-dbg run-stop <session_id>');
        return renderTool('run-stop', await client.callTool('stop_run_session', { session_id: id }), globals);
    }

    if (cmd === 'run-console') {
        const { positionals, flags } = parseSubOptions(tail, { valueFlags: ['--lines', '--offset', '--max-chars'] });
        const id = positionals[0];
        if (!id) throw new BridgeClientError('Usage: rider-dbg run-console <session_id>');
        const args = { session_id: id };
        if (flags['--lines'] !== undefined) args.lines = parseOptionalInt(flags['--lines'], '--lines');
        if (flags['--offset'] !== undefined) args.offset = parseOptionalInt(flags['--offset'], '--offset');
        if (flags['--max-chars'] !== undefined) args.max_chars = parseOptionalInt(flags['--max-chars'], '--max-chars');
        return renderTool('console', await client.callTool('get_run_console_output', args), globals);
    }

    if (cmd === 'sessions') {
        return renderTool('sessions', await client.callTool('list_debug_sessions', {}), globals);
    }

    if (cmd === 'start') {
        const configName = tail[0];
        if (!configName) throw new BridgeClientError('Usage: rider-dbg start <configuration_name>');
        return renderTool('start', await client.callTool('start_debug_session', { configuration_name: configName }), globals);
    }

    if (cmd === 'stop') {
        return renderTool('stop', await client.callTool('stop_debug_session', withSession({}, globals)), globals);
    }

    if (cmd === 'status') {
        const { flags } = parseSubOptions(tail, {
            valueFlags: ['--frames', '--context'],
            boolFlags: ['--no-vars', '--no-source'],
        });
        const args = withSession({}, globals);
        if (flags['--frames'] !== undefined) args.max_stack_frames = parseOptionalInt(flags['--frames'], '--frames');
        if (flags['--context'] !== undefined) args.source_context_lines = parseOptionalInt(flags['--context'], '--context');
        if (flags['--no-vars']) args.include_variables = false;
        if (flags['--no-source']) args.include_source_context = false;
        return renderTool('status', await client.callTool('get_debug_session_status', args), globals);
    }

    if (cmd === 'console') {
        const { flags } = parseSubOptions(tail, { valueFlags: ['--lines', '--offset', '--max-chars'] });
        const args = withSession({}, globals);
        if (flags['--lines'] !== undefined) args.lines = parseOptionalInt(flags['--lines'], '--lines');
        if (flags['--offset'] !== undefined) args.offset = parseOptionalInt(flags['--offset'], '--offset');
        if (flags['--max-chars'] !== undefined) args.max_chars = parseOptionalInt(flags['--max-chars'], '--max-chars');
        try {
            return renderTool('console', await client.callTool('get_console_output', args), globals);
        } catch (err) {
            const msg = String(err?.message || '');
            if (!msg.includes('RiderDebugDisabledExecutionConsole') && !msg.includes('Console output is not available as text')) {
                throw err;
            }
            const playtestUrl = resolvePlaytestUrl({ playtestUrl: globals.playtestUrl ?? client.playtestUrl });
            const fb = await fetchUnityPlaytestConsole({
                playtestUrl,
                lines: args.lines ?? 50,
                all: true,
            });
            if (!fb) {
                throw new BridgeClientError(
                    `${msg}. Unity Playtest bridge at ${playtestUrl} is offline; start UnityPlaytest or run "unity-playtest console".`,
                    { exitCode: 1 }
                );
            }
            if (globals.json) {
                return { text: JSON.stringify(fb, null, 2), raw: fb };
            }
            const linesOut = fb.logs.map((l) => `[${l.seq}] ${l.timestamp} ${l.level}: ${l.message}`);
            const bodyText = linesOut.length > 0 ? linesOut.join('\n') : '(no logs)';
            return {
                text: `[Fallback: Unity Console via unity-playtest (Rider Unity Attach disables IDE console)]\n${bodyText}`,
                raw: fb,
            };
        }
    }

    if (cmd === 'bp') {
        const [sub, ...bpTail] = tail;
        if (sub === 'list') {
            const { flags } = parseSubOptions(bpTail, { valueFlags: ['--file'] });
            const res = await client.callTool('list_breakpoints', {});
            if (flags['--file']) {
                const payload = parseToolPayload(res);
                if (payload && Array.isArray(payload.breakpoints)) {
                    const needle = flags['--file'].toLowerCase();
                    payload.breakpoints = payload.breakpoints.filter((b) => String(b.file || '').toLowerCase().includes(needle));
                    payload.totalCount = payload.breakpoints.length;
                    payload.enabledCount = payload.breakpoints.filter((b) => b.enabled).length;
                    res.data = payload;
                }
            }
            return renderTool('bp-list', res, globals);
        }
        if (sub === 'set') {
            const { positionals, flags } = parseSubOptions(bpTail, {
                valueFlags: ['--cond', '--log', '--suspend', '--timeout'],
                boolFlags: ['--temp', '--disabled', '--sync', '--resume-play', '--no-hotreload-check'],
            });
            const target = positionals[0];
            if (!target) throw new BridgeClientError('Usage: rider-dbg bp set <file>:<line> [--cond <expr>] [--log <msg>] [--suspend all|thread|none] [--sync]');
            const { file, line } = splitFileLine(target);
            const args = { file_path: file, line };
            if (flags['--cond'] !== undefined) args.condition = flags['--cond'];
            if (flags['--log'] !== undefined) args.log_message = flags['--log'];
            if (flags['--suspend'] !== undefined) {
                args.suspend_policy = flags['--suspend'];
            } else if (flags['--log'] !== undefined) {
                args.suspend_policy = 'none';
            }
            if (flags['--temp']) args.temporary = true;
            if (flags['--disabled']) args.enabled = false;

            const playtestUrl = resolvePlaytestUrl({ playtestUrl: globals.playtestUrl ?? client.playtestUrl });
            const shouldAutoSync = Boolean(flags['--sync']) || process.env.RIDER_DBG_AUTO_SYNC_HOTRELOAD === '1';
            const timeoutSec = flags['--timeout'] !== undefined
                ? parseOptionalInt(flags['--timeout'], '--timeout')
                : DEFAULT_SYNC_TIMEOUT_SEC;
            let hotReloadCheck = null;
            let syncedHotReload = false;

            if (!flags['--no-hotreload-check']) {
                hotReloadCheck = await inspectHotReloadForFile(file, {
                    playtestUrl,
                    projectPath: globals.project ?? client.projectPath,
                });
                if (hotReloadCheck?.dirty && shouldAutoSync) {
                    await syncHotReloadAndWait({
                        playtestUrl,
                        resumePlayMode: Boolean(flags['--resume-play']),
                        timeoutSec,
                    });
                    syncedHotReload = true;
                }
            }

            let res = await client.callTool('set_breakpoint', args);
            let payload = parseToolPayload(res);
            if (syncedHotReload && payload && payload.verified === false) {
                await client.callTool('rebind_breakpoints', { file_path: file });
                const listRes = await client.callTool('list_breakpoints', {});
                const listPayload = parseToolPayload(listRes);
                const updatedBp = listPayload?.breakpoints?.find((b) => b.id === payload.breakpointId);
                if (updatedBp && updatedBp.verified !== undefined) {
                    payload.verified = updatedBp.verified;
                    payload.verificationMessage = updatedBp.verificationMessage ?? null;
                    res.data = payload;
                }
            }

            const rendered = renderTool('bp-set', res, globals);
            if (!globals.json && hotReloadCheck?.dirty && !syncedHotReload) {
                rendered.text += `\n[WARN] ${hotReloadCheck.reason}. Run "rider-dbg bp sync" or pass "--sync" to refresh Unity PDBs.`;
            } else if (syncedHotReload && !globals.json) {
                rendered.text += '\n[SYNC] Unity Hot-Reload recompiled & PDB refreshed before setting breakpoint.';
            }
            return rendered;
        }
        if (sub === 'rebind') {
            const { flags } = parseSubOptions(bpTail, { valueFlags: ['--file'] });
            const args = {};
            if (flags['--file']) args.file_path = flags['--file'];
            return renderTool('bp-rebind', await client.callTool('rebind_breakpoints', args), globals);
        }
        if (sub === 'sync') {
            const { flags } = parseSubOptions(bpTail, {
                valueFlags: ['--file', '--timeout'],
                boolFlags: ['--resume-play'],
            });
            const playtestUrl = resolvePlaytestUrl({ playtestUrl: globals.playtestUrl ?? client.playtestUrl });
            const timeoutSec = flags['--timeout'] !== undefined
                ? parseOptionalInt(flags['--timeout'], '--timeout')
                : DEFAULT_SYNC_TIMEOUT_SEC;
            const syncInfo = await syncHotReloadAndWait({
                playtestUrl,
                resumePlayMode: Boolean(flags['--resume-play']),
                timeoutSec,
            });
            const rebindArgs = {};
            if (flags['--file']) rebindArgs.file_path = flags['--file'];
            const rebindRes = await client.callTool('rebind_breakpoints', rebindArgs);
            if (globals.json) {
                const rebindData = parseToolPayload(rebindRes) || rebindRes;
                const combined = { synced: true, playModeResumed: Boolean(syncInfo.status?.isPlaying), ...rebindData };
                return { text: JSON.stringify(combined, null, 2), raw: combined };
            }
            const formatted = formatCompactResult('bp-rebind', rebindRes);
            return {
                text: `Synced Unity PDB (PlayMode: ${syncInfo.status?.isPlaying ? 'ON' : 'OFF'})\n${formatted}`,
                raw: rebindRes,
            };
        }
        if (sub === 'rm' || sub === 'remove') {
            const target = bpTail[0];
            if (!target) throw new BridgeClientError('Usage: rider-dbg bp rm <id|file:line>');
            let breakpointId = target;
            if (/:\d+$/.test(target)) {
                const { file, line } = splitFileLine(target);
                const listRes = await client.callTool('list_breakpoints', {});
                const payload = parseToolPayload(listRes);
                const normTarget = normalizePathMatch(file);
                const match = payload?.breakpoints?.find((b) =>
                    b.line === line && (normalizePathMatch(b.file) === normTarget || normalizePathMatch(b.file).endsWith(`/${normTarget}`))
                );
                if (!match) {
                    throw new BridgeClientError(`No breakpoint found at ${file}:${line}`);
                }
                breakpointId = match.id;
            }
            return renderTool('bp-rm', await client.callTool('remove_breakpoint', { breakpoint_id: breakpointId }), globals);
        }
        throw new BridgeClientError('Usage: rider-dbg bp <list|set|rm|rebind|sync> ...');
    }

    if (cmd === 'wait') {
        const { flags } = parseSubOptions(tail, { valueFlags: ['--timeout', '--bp'] });
        const timeoutSec = flags['--timeout'] !== undefined ? parseOptionalInt(flags['--timeout'], '--timeout') : 30;
        const args = withSession({ timeout: timeoutSec }, globals);
        if (flags['--bp']) {
            args.breakpoint_ids = flags['--bp'].split(',').map((s) => s.trim()).filter(Boolean);
        }
        const httpTimeoutMs = Math.max(client.timeoutMs, timeoutSec * 1000 + 5000);
        return renderTool('wait', await client.callTool('wait_for_pause', args, { timeoutMs: httpTimeoutMs }), globals);
    }

    if (cmd === 'resume') {
        return renderTool('resume', await client.callTool('resume_execution', withSession({}, globals)), globals);
    }

    if (cmd === 'pause') {
        return renderTool('pause', await client.callTool('pause_execution', withSession({}, globals)), globals);
    }

    if (cmd === 'step') {
        const dir = tail[0];
        const map = { over: 'step_over', into: 'step_into', out: 'step_out' };
        if (!map[dir]) throw new BridgeClientError('Usage: rider-dbg step <over|into|out>');
        return renderTool('step', await client.callTool(map[dir], withSession({}, globals)), globals);
    }

    if (cmd === 'run-to') {
        const target = tail[0];
        if (!target) throw new BridgeClientError('Usage: rider-dbg run-to <file>:<line>');
        const { file, line } = splitFileLine(target);
        return renderTool('run-to', await client.callTool('run_to_line', withSession({ file_path: file, line }, globals)), globals);
    }

    if (cmd === 'stack') {
        const { flags } = parseSubOptions(tail, { valueFlags: ['--max'] });
        const args = withSession({}, globals);
        if (flags['--max'] !== undefined) args.max_frames = parseOptionalInt(flags['--max'], '--max');
        return renderTool('stack', await client.callTool('get_stack_trace', args), globals);
    }

    if (cmd === 'frame') {
        const idx = parseOptionalInt(tail[0], 'frame_index');
        if (idx === undefined || idx < 0) throw new BridgeClientError('Usage: rider-dbg frame <index>');
        return renderTool('frame', await client.callTool('select_stack_frame', withSession({ frame_index: idx }, globals)), globals);
    }

    if (cmd === 'threads') {
        return renderTool('threads', await client.callTool('list_threads', withSession({}, globals)), globals);
    }

    if (cmd === 'vars') {
        const { flags } = parseSubOptions(tail, { valueFlags: ['--frame'] });
        const args = withSession({}, globals);
        if (flags['--frame'] !== undefined) args.frame_index = parseOptionalInt(flags['--frame'], '--frame');
        return renderTool('vars', await client.callTool('get_variables', args), globals);
    }

    if (cmd === 'set-var') {
        const [variableName, newValue] = tail;
        if (!variableName || newValue === undefined) throw new BridgeClientError('Usage: rider-dbg set-var <name> <value>');
        return renderTool(
            'set-var',
            await client.callTool('set_variable', withSession({ variable_name: variableName, new_value: newValue }, globals)),
            globals
        );
    }

    if (cmd === 'eval') {
        const { positionals, flags } = parseSubOptions(tail, { valueFlags: ['--frame'] });
        const expression = positionals[0];
        if (!expression) throw new BridgeClientError('Usage: rider-dbg eval <expression> [--frame N]');
        const args = withSession({ expression }, globals);
        if (flags['--frame'] !== undefined) args.frame_index = parseOptionalInt(flags['--frame'], '--frame');
        return renderTool('eval', await client.callTool('evaluate_expression', args), globals);
    }

    if (cmd === 'source') {
        const { positionals, flags } = parseSubOptions(tail, { valueFlags: ['--before', '--after'] });
        const args = withSession({}, globals);
        if (positionals[0]) {
            const { file, line } = splitFileLine(positionals[0]);
            args.file_path = file;
            args.line = line;
        }
        if (flags['--before'] !== undefined) args.lines_before = parseOptionalInt(flags['--before'], '--before');
        if (flags['--after'] !== undefined) args.lines_after = parseOptionalInt(flags['--after'], '--after');
        return renderTool('source', await client.callTool('get_source_context', args), globals);
    }

    if (cmd === 'call') {
        const toolName = tail[0];
        if (!toolName) throw new BridgeClientError('Usage: rider-dbg call <toolName> [jsonArgs]');
        let parsedArgs = {};
        if (tail[1] !== undefined) {
            try {
                parsedArgs = JSON.parse(tail[1]);
            } catch (err) {
                throw new BridgeClientError(`Invalid jsonArgs: ${err.message}`);
            }
            if (!parsedArgs || typeof parsedArgs !== 'object' || Array.isArray(parsedArgs)) {
                throw new BridgeClientError('jsonArgs must be a JSON object');
            }
        }
        return renderTool(toolName, await client.callTool(toolName, parsedArgs), globals);
    }

    throw new BridgeClientError(`Unknown command: ${cmd}. Run "rider-dbg --help" for usage.`);
}

function renderTool(command, response, globals) {
    if (globals.json) {
        return { text: JSON.stringify(response, null, 2), raw: response };
    }
    return { text: formatCompactResult(command, response), raw: response };
}

import assert from 'node:assert/strict';
import http from 'node:http';
import { execFile } from 'node:child_process';
import { promisify } from 'node:util';
import test from 'node:test';
import { fileURLToPath } from 'node:url';
import path from 'node:path';
import { RiderBridgeClient, BridgeClientError } from '../lib/client.mjs';
import { dispatchCommand, extractGlobalArgs, splitFileLine } from '../lib/commands.mjs';
import { DEFAULT_SYNC_TIMEOUT_SEC } from '../lib/hotreload.mjs';

const execFileAsync = promisify(execFile);
const __dirname = path.dirname(fileURLToPath(import.meta.url));
const CLI_BIN = path.resolve(__dirname, '../bin/rider-dbg.mjs');

function startMockBridge() {
    const calls = [];
    const server = http.createServer(async (req, res) => {
        const chunks = [];
        for await (const chunk of req) chunks.push(chunk);
        const bodyRaw = Buffer.concat(chunks).toString('utf8');
        const body = bodyRaw ? JSON.parse(bodyRaw) : {};
        calls.push({ method: req.method, url: req.url, body });

        res.setHeader('Content-Type', 'application/json');
        if (req.method === 'GET' && req.url === '/health') {
            res.end(JSON.stringify({
                ok: true,
                name: 'Rider Debugger Bridge',
                version: '5.5.2',
                ide: 'Rider',
                host: '127.0.0.1',
                port: server.address().port,
                toolCount: 27,
                projects: [{ name: 'musedash2', basePath: 'C:/MyApp-Pero/UnityProjects/musedash2' }],
            }));
            return;
        }
        if (req.method === 'GET' && req.url === '/tools') {
            res.end(JSON.stringify({
                ok: true,
                tools: [
                    { name: 'set_breakpoint', description: 'Sets a breakpoint\nmore', enabled: true },
                    { name: 'evaluate_expression', description: 'Evaluate', enabled: false },
                ],
            }));
            return;
        }
        if (req.method === 'POST' && req.url.startsWith('/call/')) {
            const tool = decodeURIComponent(req.url.slice('/call/'.length));
            if (tool === 'list_breakpoints') {
                const payload = {
                    breakpoints: [
                        {
                            id: 'bp-1',
                            type: 'line',
                            file: 'C:/MyApp-Pero/UnityProjects/musedash2/Assets/Scripts/Player.cs',
                            line: 42,
                            enabled: true,
                            suspendPolicy: 'none',
                            logMessage: 'hp={hp}',
                        },
                    ],
                    totalCount: 1,
                    enabledCount: 1,
                };
                res.end(JSON.stringify({ ok: true, tool, durationMs: 2, text: JSON.stringify(payload), data: payload }));
                return;
            }
            if (tool === 'fail_tool') {
                res.end(JSON.stringify({ ok: false, tool, durationMs: 1, error: 'Session must be paused' }));
                return;
            }
            const payload = { echoTool: tool, args: body };
            res.end(JSON.stringify({ ok: true, tool, durationMs: 3, text: JSON.stringify(payload), data: payload }));
            return;
        }
        res.statusCode = 404;
        res.end(JSON.stringify({ ok: false, error: 'Not found' }));
    });

    return new Promise((resolve) => {
        server.listen(0, '127.0.0.1', () => {
            resolve({ server, port: server.address().port, calls });
        });
    });
}

test('splitFileLine handles Windows drive paths and rejects invalid values', () => {
    assert.deepEqual(splitFileLine('C:\\Work\\Scripts\\Player.cs:42'), {
        file: 'C:\\Work\\Scripts\\Player.cs',
        line: 42,
    });
    assert.deepEqual(splitFileLine('Assets/Test.cs:1'), { file: 'Assets/Test.cs', line: 1 });
    assert.throws(() => splitFileLine('NoLineHere'), BridgeClientError);
    assert.throws(() => splitFileLine('C:\\Work\\File.cs:0'), BridgeClientError);
});

test('dispatchCommand maps breakpoints, logpoint default none, rm by file:line, and wait', async () => {
    const mock = await startMockBridge();
    try {
        const client = new RiderBridgeClient({ port: mock.port, project: 'C:/MyApp-Pero/UnityProjects/musedash2' });
        const { globals } = extractGlobalArgs([]);

        const healthOut = await dispatchCommand(client, globals, ['ping']);
        assert.match(healthOut.text, /Rider Debugger Bridge v5\.5\.2/);
        assert.match(healthOut.text, /musedash2/);

        const toolsOut = await dispatchCommand(client, globals, ['tools']);
        assert.match(toolsOut.text, /evaluate_expression \[disabled\]/);

        await dispatchCommand(client, globals, ['bp', 'set', 'C:\\Repo\\Player.cs:42', '--log', 'hp={hp}', '--no-hotreload-check']);
        const setCall = mock.calls.at(-1);
        assert.equal(setCall.url, '/call/set_breakpoint');
        assert.equal(setCall.body.file_path, 'C:\\Repo\\Player.cs');
        assert.equal(setCall.body.line, 42);
        assert.equal(setCall.body.log_message, 'hp={hp}');
        assert.equal(setCall.body.suspend_policy, 'none');
        assert.equal(setCall.body.project_path, 'C:/MyApp-Pero/UnityProjects/musedash2');

        await dispatchCommand(client, globals, ['bp', 'rm', 'Player.cs:42']);
        assert.equal(mock.calls.at(-1).url, '/call/remove_breakpoint');
        assert.deepEqual(mock.calls.at(-1).body, {
            breakpoint_id: 'bp-1',
            project_path: 'C:/MyApp-Pero/UnityProjects/musedash2',
        });

        await dispatchCommand(client, globals, ['wait', '--timeout', '12', '--bp', 'bp-1,bp-2']);
        assert.equal(mock.calls.at(-1).url, '/call/wait_for_pause');
        assert.deepEqual(mock.calls.at(-1).body.breakpoint_ids, ['bp-1', 'bp-2']);
        assert.equal(mock.calls.at(-1).body.timeout, 12);
    } finally {
        mock.server.close();
    }
});

test('CLI binary runs end-to-end with --json and reports offline connection errors cleanly', async () => {
    const mock = await startMockBridge();
    try {
        const { stdout } = await execFileAsync(process.execPath, [
            CLI_BIN,
            '--port',
            String(mock.port),
            '--json',
            'eval',
            'player.hp + 1',
            '--frame',
            '2',
        ]);
        const parsed = JSON.parse(stdout);
        assert.equal(parsed.ok, true);
        assert.equal(parsed.data.args.expression, 'player.hp + 1');
        assert.equal(parsed.data.args.frame_index, 2);
    } finally {
        mock.server.close();
    }

    await assert.rejects(
        execFileAsync(process.execPath, [CLI_BIN, '--port', String(mock.port), 'ping']),
        (err) => err.code === 2 && /Cannot connect to Rider Debugger Bridge/.test(err.stderr)
    );
});

test('hot-reload awareness warns on dirty scripts, supports bp set --sync, bp rebind, and bp sync', async () => {
    let recompiled = false;
    let rebindCalled = false;
    const playtestCalls = [];
    const playtestServer = http.createServer(async (req, res) => {
        const chunks = [];
        for await (const chunk of req) chunks.push(chunk);
        const bodyRaw = Buffer.concat(chunks).toString('utf8');
        const body = bodyRaw ? JSON.parse(bodyRaw) : {};
        playtestCalls.push({ method: req.method, url: req.url, body });

        res.setHeader('Content-Type', 'application/json');
        if (req.method === 'GET' && req.url === '/status') {
            res.end(JSON.stringify({
                isEnabled: true,
                isPlaying: true,
                hasHotReloadDirtyPatches: !recompiled,
                hasPendingUnityCompilation: false,
            }));
            return;
        }
        if (req.method === 'GET' && req.url === '/hotreload') {
            res.end(JSON.stringify({
                isInstalled: true,
                isWatching: true,
                status: recompiled ? '正在监听 C# 脚本' : '已热重载',
                hasPendingUnityCompilation: false,
                isWaitingForUnityCompilation: false,
                dirtyAssemblies: recompiled ? [] : ['Assembly-CSharp'],
                changedScripts: recompiled ? [] : ['Assets/Scripts/Player.cs'],
                recentTimeline: recompiled
                    ? []
                    : [{ time: '12:00:00', assembly: 'Assembly-CSharp', outcome: '已热重载', scripts: ['Assets/Scripts/Player.cs'], methods: [] }],
            }));
            return;
        }
        if (req.method === 'POST' && req.url === '/hotreload') {
            if (body.command === 'recompile') {
                recompiled = true;
            }
            res.end(JSON.stringify({
                isInstalled: true,
                isWatching: true,
                status: '正在等待 Unity 重编译',
                hasPendingUnityCompilation: false,
                isWaitingForUnityCompilation: false,
                dirtyAssemblies: [],
                changedScripts: [],
            }));
            return;
        }
        if (req.method === 'GET' && req.url.startsWith('/console')) {
            res.end(JSON.stringify({
                totalBuffered: 2,
                logs: [
                    { seq: 101, timestamp: '19:14:11.226', level: 'Log', message: 'hit_ok' },
                ],
            }));
            return;
        }
        res.statusCode = 404;
        res.end('{}');
    });

    const mockBridgeServer = http.createServer(async (req, res) => {
        const chunks = [];
        for await (const chunk of req) chunks.push(chunk);
        const bodyRaw = Buffer.concat(chunks).toString('utf8');
        const body = bodyRaw ? JSON.parse(bodyRaw) : {};
        res.setHeader('Content-Type', 'application/json');
        if (req.method === 'POST' && req.url === '/call/set_breakpoint') {
            const verified = recompiled || rebindCalled;
            const payload = {
                breakpointId: 'bp-hr-1',
                status: 'set',
                verified,
                message: verified ? 'Breakpoint set at Player.cs:42' : 'Breakpoint set at Player.cs:42 (unverified)',
                file: body.file_path,
                line: body.line,
                verificationMessage: verified ? null : 'PDB checksum mismatch',
            };
            res.end(JSON.stringify({ ok: true, tool: 'set_breakpoint', data: payload }));
            return;
        }
        if (req.method === 'POST' && req.url === '/call/rebind_breakpoints') {
            rebindCalled = true;
            const payload = {
                reboundCount: 1,
                verifiedCount: 1,
                unverifiedCount: 0,
                breakpoints: [{
                    id: 'bp-hr-1',
                    type: 'line',
                    file: 'C:/Repo/Assets/Scripts/Player.cs',
                    line: 42,
                    enabled: true,
                    suspendPolicy: 'all',
                    verified: true,
                }],
                message: 'Rebound 1 breakpoint(s): 1 verified, 0 unverified.',
            };
            res.end(JSON.stringify({ ok: true, tool: 'rebind_breakpoints', data: payload }));
            return;
        }
        if (req.method === 'POST' && req.url === '/call/list_breakpoints') {
            const payload = {
                breakpoints: [{
                    id: 'bp-hr-1',
                    type: 'line',
                    file: 'C:/Repo/Assets/Scripts/Player.cs',
                    line: 42,
                    enabled: true,
                    suspendPolicy: 'all',
                    verified: false,
                    verificationMessage: 'Unbound in active session',
                }],
                totalCount: 1,
                enabledCount: 1,
            };
            res.end(JSON.stringify({ ok: true, tool: 'list_breakpoints', data: payload }));
            return;
        }
        if (req.method === 'POST' && req.url === '/call/get_console_output') {
            res.end(JSON.stringify({
                ok: false,
                tool: 'get_console_output',
                error: 'Console output is not available as text for this debugger (com.jetbrains.rider.debugger.RiderDebugDisabledExecutionConsole)',
            }));
            return;
        }
        res.statusCode = 404;
        res.end(JSON.stringify({ ok: false, error: 'Not found' }));
    });

    await new Promise((resolve) => playtestServer.listen(0, '127.0.0.1', resolve));
    await new Promise((resolve) => mockBridgeServer.listen(0, '127.0.0.1', resolve));
    try {
        const ptUrl = `http://127.0.0.1:${playtestServer.address().port}`;
        const client = new RiderBridgeClient({ port: mockBridgeServer.address().port, playtestUrl: ptUrl });
        const { globals } = extractGlobalArgs(['--playtest-url', ptUrl]);

        // 1. Dirty hot-reload without --sync warns and reports UNVERIFIED
        const warnOut = await dispatchCommand(client, globals, ['bp', 'set', 'C:/Repo/Assets/Scripts/Player.cs:42']);
        assert.match(warnOut.text, /\[UNVERIFIED\]/);
        assert.match(warnOut.text, /\[WARN\].*bp sync/);

        // 2. bp list displays UNVERIFIED badge and reason
        const listOut = await dispatchCommand(client, globals, ['bp', 'list']);
        assert.match(listOut.text, /UNVERIFIED.*Unbound in active session/);

        // 3. bp set --sync triggers recompile & sets verified breakpoint
        const syncSetOut = await dispatchCommand(client, globals, ['bp', 'set', 'C:/Repo/Assets/Scripts/Player.cs:42', '--sync', '--resume-play']);
        assert.match(syncSetOut.text, /\[VERIFIED\]/);
        assert.match(syncSetOut.text, /\[SYNC\]/);
        const recompileCall = playtestCalls.find((c) => c.method === 'POST' && c.url === '/hotreload');
        assert.ok(recompileCall);
        assert.equal(recompileCall.body.command, 'recompile');
        assert.equal(recompileCall.body.isResumePlayMode, true);

        // 4. bp rebind and bp sync execute cleanly
        const rebindOut = await dispatchCommand(client, globals, ['bp', 'rebind']);
        assert.match(rebindOut.text, /Rebound 1 breakpoint/);
        const bpSyncOut = await dispatchCommand(client, globals, ['bp', 'sync', '--resume-play']);
        assert.match(bpSyncOut.text, /Synced Unity PDB \(PlayMode: ON\)/);

        // 5. console falls back to unity-playtest /console on RiderDebugDisabledExecutionConsole & timeout default
        assert.equal(DEFAULT_SYNC_TIMEOUT_SEC, 180);
        const consoleOut = await dispatchCommand(client, globals, ['console', '--lines', '10']);
        assert.match(consoleOut.text, /Fallback: Unity Console via unity-playtest/);
        assert.match(consoleOut.text, /\[101\] 19:14:11\.226 Log: hit_ok/);
    } finally {
        playtestServer.close();
        mockBridgeServer.close();
    }
});

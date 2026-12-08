import assert from 'node:assert/strict';
import http from 'node:http';
import { execFile } from 'node:child_process';
import { promisify } from 'node:util';
import test from 'node:test';
import { fileURLToPath } from 'node:url';
import path from 'node:path';
import { RiderBridgeClient, BridgeClientError } from '../lib/client.mjs';
import { dispatchCommand, extractGlobalArgs, splitFileLine } from '../lib/commands.mjs';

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

        await dispatchCommand(client, globals, ['bp', 'set', 'C:\\Repo\\Player.cs:42', '--log', 'hp={hp}']);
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

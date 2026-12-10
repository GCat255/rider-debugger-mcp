import fs from 'node:fs';
import path from 'node:path';
import { BridgeClientError } from './client.mjs';

const DEFAULT_PLAYTEST_PORT = 13100;
export const DEFAULT_SYNC_TIMEOUT_SEC = 180;

export function resolvePlaytestUrl(opts = {}) {
    if (opts.playtestUrl) {
        return String(opts.playtestUrl).replace(/\/$/, '');
    }
    if (process.env.UNITY_PLAYTEST_URL) {
        return String(process.env.UNITY_PLAYTEST_URL).replace(/\/$/, '');
    }
    const port = Number(process.env.UNITY_PLAYTEST_PORT || DEFAULT_PLAYTEST_PORT);
    return `http://127.0.0.1:${Number.isFinite(port) && port > 0 ? port : DEFAULT_PLAYTEST_PORT}`;
}

function normalizePath(p) {
    return String(p || '').replace(/^file:\/+/, '').replace(/\\/g, '/').toLowerCase();
}

function scriptMatchesTarget(candidatePath, targetFile) {
    const a = normalizePath(candidatePath);
    const b = normalizePath(targetFile);
    if (!a || !b) return false;
    return a === b || b.endsWith(`/${a}`) || a.endsWith(`/${b}`);
}

function sleep(ms) {
    return new Promise((resolve) => setTimeout(resolve, ms));
}

async function fetchJson(url, { method = 'GET', body, timeoutMs = 800 } = {}) {
    const init = {
        method,
        headers: { Accept: 'application/json' },
        signal: AbortSignal.timeout(timeoutMs),
    };
    if (body !== undefined) {
        init.headers['Content-Type'] = 'application/json';
        init.body = JSON.stringify(body);
    }
    const response = await fetch(url, init);
    const text = await response.text();
    let parsed = {};
    try {
        parsed = text ? JSON.parse(text) : {};
    } catch {
        parsed = { raw: text };
    }
    if (!response.ok) {
        throw new Error(parsed.error || `HTTP ${response.status}`);
    }
    return parsed;
}

function findUnityProjectRoot(filePath, explicitProjectPath) {
    if (explicitProjectPath && fs.existsSync(path.join(explicitProjectPath, 'Assets'))) {
        return explicitProjectPath;
    }
    let dir = path.dirname(path.resolve(filePath));
    for (let i = 0; i < 12; i++) {
        if (fs.existsSync(path.join(dir, 'Assets')) && fs.existsSync(path.join(dir, 'Library', 'ScriptAssemblies'))) {
            return dir;
        }
        const parent = path.dirname(dir);
        if (parent === dir) break;
        dir = parent;
    }
    return null;
}

function checkPdbMtimeFallback(filePath, projectPath) {
    try {
        if (!fs.existsSync(filePath)) return null;
        const root = findUnityProjectRoot(filePath, projectPath);
        if (!root) return null;

        const pdbDir = path.join(root, 'Library', 'ScriptAssemblies');
        if (!fs.existsSync(pdbDir)) return null;

        const csStat = fs.statSync(filePath);
        let latestPdbMtime = 0;
        for (const name of fs.readdirSync(pdbDir)) {
            if (!name.endsWith('.pdb')) continue;
            const st = fs.statSync(path.join(pdbDir, name));
            if (st.mtimeMs > latestPdbMtime) latestPdbMtime = st.mtimeMs;
        }

        if (latestPdbMtime > 0 && csStat.mtimeMs > latestPdbMtime + 500) {
            return {
                detected: true,
                source: 'pdb-mtime',
                dirty: true,
                reason: 'Source file is newer than Library/ScriptAssemblies/*.pdb (hot-reloaded or uncompiled)',
            };
        }
    } catch {
        // Fallback heuristic must never break breakpoint commands.
    }
    return null;
}

export async function inspectHotReloadForFile(filePath, { playtestUrl, projectPath } = {}) {
    const baseUrl = resolvePlaytestUrl({ playtestUrl });
    try {
        const hr = await fetchJson(`${baseUrl}/hotreload`, { timeoutMs: 600 });
        if (hr && hr.isInstalled) {
            const changed = Array.isArray(hr.changedScripts) ? hr.changedScripts : [];
            const dirtyAssemblies = Array.isArray(hr.dirtyAssemblies) ? hr.dirtyAssemblies : [];
            const timeline = Array.isArray(hr.recentTimeline) ? hr.recentTimeline : [];

            const matchedChanged = changed.some((s) => scriptMatchesTarget(s, filePath));
            const matchedTimeline = timeline.some(
                (entry) => Array.isArray(entry.scripts) && entry.scripts.some((s) => scriptMatchesTarget(s, filePath))
            );
            const isDirty = matchedChanged || matchedTimeline || (hr.hasPendingUnityCompilation && dirtyAssemblies.length > 0);

            if (isDirty) {
                return {
                    detected: true,
                    source: 'unity-playtest',
                    dirty: true,
                    isWatching: Boolean(hr.isWatching),
                    status: hr.status || '',
                    dirtyAssemblies,
                    changedScripts: changed,
                    reason: matchedChanged || matchedTimeline
                        ? 'Target script was modified/patched via Pero Hot Reload without full Unity PDB rebuild'
                        : `Pero Hot Reload has pending compilation (${dirtyAssemblies.join(', ')})`,
                };
            }
            return {
                detected: true,
                source: 'unity-playtest',
                dirty: false,
                isWatching: Boolean(hr.isWatching),
                status: hr.status || '',
                dirtyAssemblies,
                changedScripts: changed,
            };
        }
    } catch {
        // Playtest bridge offline; fall back to local PDB mtime check.
    }

    return checkPdbMtimeFallback(filePath, projectPath) || { detected: false, dirty: false };
}

export async function fetchUnityPlaytestConsole({ playtestUrl, lines = 50, all = true, level = 'all' } = {}) {
    const baseUrl = resolvePlaytestUrl({ playtestUrl });
    try {
        const res = await fetchJson(
            `${baseUrl}/console?all=${all ? 1 : 0}&level=${encodeURIComponent(level)}`,
            { timeoutMs: 3000 }
        );
        const allLogs = Array.isArray(res.logs) ? res.logs : [];
        const limit = Number.isInteger(lines) && lines > 0 ? lines : 50;
        return {
            source: 'unity-playtest',
            url: baseUrl,
            totalBuffered: res.totalBuffered ?? allLogs.length,
            logs: allLogs.slice(-limit),
        };
    } catch {
        return null;
    }
}

export async function syncHotReloadAndWait({ playtestUrl, resumePlayMode = false, timeoutSec = DEFAULT_SYNC_TIMEOUT_SEC } = {}) {
    const baseUrl = resolvePlaytestUrl({ playtestUrl });
    const deadline = Date.now() + Math.max(5, timeoutSec) * 1000;

    let triggerRes;
    try {
        triggerRes = await fetchJson(`${baseUrl}/hotreload`, {
            method: 'POST',
            body: { command: 'recompile', isResumePlayMode: Boolean(resumePlayMode) },
            timeoutMs: 5000,
        });
    } catch (err) {
        throw new BridgeClientError(
            `Cannot trigger Unity hot-reload recompile at ${baseUrl}/hotreload: ${err.message}`,
            { exitCode: 2 }
        );
    }

    await sleep(1000);

    while (Date.now() < deadline) {
        try {
            const status = await fetchJson(`${baseUrl}/status`, { timeoutMs: 3000 });
            if (!status.hasPendingUnityCompilation && !status.hasHotReloadDirtyPatches) {
                const hr = await fetchJson(`${baseUrl}/hotreload`, { timeoutMs: 3000 });
                if (!hr.isWaitingForUnityCompilation && !hr.hasPendingUnityCompilation) {
                    if (!resumePlayMode || status.isPlaying) {
                        return { ok: true, status, hotreload: hr, triggerRes };
                    }
                }
            }
        } catch {
            // Expected while Unity Editor is performing Domain Reload.
        }
        await sleep(500);
    }

    throw new BridgeClientError(
        `Timed out after ${timeoutSec}s waiting for Unity recompilation and Domain Reload at ${baseUrl}`,
        { exitCode: 2 }
    );
}

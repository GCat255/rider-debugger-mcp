const DEFAULT_HOST = '127.0.0.1';
const DEFAULT_PORT = 29202;
const DEFAULT_TIMEOUT_MS = 15000;

export class BridgeClientError extends Error {
    constructor(message, { exitCode = 1, details = null } = {}) {
        super(message);
        this.name = 'BridgeClientError';
        this.exitCode = exitCode;
        this.details = details;
    }
}

export function resolveConnectionOptions(opts = {}) {
    const host = opts.host || process.env.RIDER_DBG_HOST || DEFAULT_HOST;
    const rawPort = opts.port ?? process.env.RIDER_DBG_PORT ?? DEFAULT_PORT;
    const port = Number.parseInt(String(rawPort), 10);
    if (!Number.isInteger(port) || port < 1 || port > 65535) {
        throw new BridgeClientError(`Invalid port: ${rawPort}`);
    }
    const timeoutMs = Number.isInteger(opts.httpTimeoutMs) && opts.httpTimeoutMs > 0
        ? opts.httpTimeoutMs
        : DEFAULT_TIMEOUT_MS;
    const projectPath = opts.project ?? process.env.RIDER_DBG_PROJECT ?? null;
    const playtestUrl = opts.playtestUrl ?? process.env.UNITY_PLAYTEST_URL ?? null;
    return { host, port, timeoutMs, projectPath, playtestUrl, baseUrl: `http://${host}:${port}` };
}

export class RiderBridgeClient {
    constructor(opts = {}) {
        const resolved = resolveConnectionOptions(opts);
        this.host = resolved.host;
        this.port = resolved.port;
        this.timeoutMs = resolved.timeoutMs;
        this.projectPath = resolved.projectPath;
        this.playtestUrl = resolved.playtestUrl;
        this.baseUrl = resolved.baseUrl;
    }

    async health() {
        return this.#request('GET', '/health');
    }

    async listTools() {
        return this.#request('GET', '/tools');
    }

    async callTool(toolName, args = {}, { timeoutMs } = {}) {
        const payload = { ...args };
        if (this.projectPath && payload.project_path === undefined) {
            payload.project_path = this.projectPath;
        }
        return this.#request('POST', `/call/${encodeURIComponent(toolName)}`, payload, timeoutMs);
    }

    async #request(method, path, body, timeoutOverrideMs) {
        const timeoutMs = timeoutOverrideMs ?? this.timeoutMs;
        const headers = { Accept: 'application/json' };
        const init = {
            method,
            headers,
            signal: AbortSignal.timeout(timeoutMs),
        };
        if (body !== undefined) {
            headers['Content-Type'] = 'application/json';
            init.body = JSON.stringify(body);
        }

        let response;
        try {
            response = await fetch(`${this.baseUrl}${path}`, init);
        } catch (err) {
            if (err?.name === 'TimeoutError' || err?.name === 'AbortError') {
                throw new BridgeClientError(
                    `Request timed out after ${timeoutMs}ms (${method} ${this.baseUrl}${path})`,
                    { exitCode: 2 }
                );
            }
            const code = err?.cause?.code || err?.code || '';
            const hint = code === 'ECONNREFUSED'
                ? `Cannot connect to Rider Debugger Bridge at ${this.baseUrl}. Ensure Rider is open with the plugin installed (default port ${DEFAULT_PORT}).`
                : `HTTP request failed (${this.baseUrl}${path}): ${err.message}`;
            throw new BridgeClientError(hint, { exitCode: 2 });
        }

        const rawText = await response.text();
        let parsed;
        try {
            parsed = rawText ? JSON.parse(rawText) : {};
        } catch {
            throw new BridgeClientError(
                `Invalid JSON response (HTTP ${response.status}): ${rawText.slice(0, 300)}`,
                { exitCode: 1 }
            );
        }

        if (!response.ok || parsed.ok === false) {
            throw new BridgeClientError(
                parsed.error || `HTTP ${response.status}`,
                { exitCode: 1, details: parsed }
            );
        }

        return parsed;
    }
}

#!/usr/bin/env node

import { BridgeClientError, RiderBridgeClient } from '../lib/client.mjs';
import { dispatchCommand, extractGlobalArgs } from '../lib/commands.mjs';

async function main() {
    const { globals, rest } = extractGlobalArgs(process.argv.slice(2));
    const client = new RiderBridgeClient({
        host: globals.host,
        port: globals.port,
        project: globals.project,
        httpTimeoutMs: globals.httpTimeoutMs,
    });
    const result = await dispatchCommand(client, globals, rest);
    if (result.text) {
        process.stdout.write(`${result.text}\n`);
    }
}

main().catch((err) => {
    if (err instanceof BridgeClientError) {
        process.stderr.write(`Error: ${err.message}\n`);
        process.exit(err.exitCode ?? 1);
    }
    process.stderr.write(`Unexpected error: ${err?.stack || err}\n`);
    process.exit(1);
});

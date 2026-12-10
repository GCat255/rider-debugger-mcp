export function parseToolPayload(response) {
    if (response?.data && typeof response.data === 'object') {
        return response.data;
    }
    if (typeof response?.text === 'string') {
        const trimmed = response.text.trim();
        if (trimmed.startsWith('{') || trimmed.startsWith('[')) {
            try {
                return JSON.parse(trimmed);
            } catch {
                // Fall back to raw text
            }
        }
    }
    return null;
}

export function formatHealth(data) {
    const projects = Array.isArray(data.projects)
        ? data.projects.map((p) => `${p.name} (${p.basePath || '-'})`).join(', ')
        : '';
    return [
        `OK ${data.name || 'Rider Debugger Bridge'} v${data.version || '?'} (${data.ide || 'IDE'})`,
        `URL: http://${data.host}:${data.port} | Tools: ${data.toolCount ?? '?'}`,
        `Projects: ${projects || '(none)'}`,
    ].join('\n');
}

export function formatToolsList(data) {
    const tools = Array.isArray(data.tools) ? data.tools : [];
    const lines = [`Tools (${tools.length}):`];
    for (const tool of tools) {
        const state = tool.enabled === false ? ' [disabled]' : '';
        const summary = String(tool.description || '').split(/\r?\n/)[0].trim();
        lines.push(`  ${tool.name}${state} - ${summary}`);
    }
    return lines.join('\n');
}

export function formatCompactResult(command, response) {
    const data = parseToolPayload(response);
    if (!data) {
        return response?.text ?? '';
    }

    if (command === 'sessions' && Array.isArray(data.sessions)) {
        if (data.sessions.length === 0) return 'No active debug sessions.';
        return data.sessions
            .map((s) => `${s.id} | ${s.name} | ${s.state}${s.isCurrent ? ' [current]' : ''}`)
            .join('\n');
    }

    if (command === 'bp-list' && Array.isArray(data.breakpoints)) {
        if (data.breakpoints.length === 0) return 'No breakpoints.';
        return data.breakpoints
            .map((b) => {
                const loc = b.file ? `${b.file}:${b.line ?? '?'}` : (b.exceptionClass || b.type);
                const flags = [
                    b.enabled ? 'on' : 'off',
                    b.suspendPolicy || 'all',
                    b.verified === false ? 'UNVERIFIED' : null,
                    b.condition ? `cond=${b.condition}` : null,
                    b.logMessage ? `log=${b.logMessage}` : null,
                ].filter(Boolean).join(', ');
                const msg = b.verified === false && b.verificationMessage ? ` — ${b.verificationMessage}` : '';
                return `${b.id} | ${loc} (${flags})${msg}`;
            })
            .join('\n');
    }

    if (command === 'bp-set' && data.breakpointId) {
        const badge = data.verified === false ? 'UNVERIFIED' : 'VERIFIED';
        const reason = data.verified === false && data.verificationMessage ? ` (${data.verificationMessage})` : '';
        return `${data.breakpointId} | ${data.file || '?'}:${data.line ?? '?'} [${badge}]${reason}`;
    }

    if (command === 'bp-rebind' && typeof data.reboundCount === 'number') {
        const lines = [data.message || `Rebound ${data.reboundCount} breakpoint(s)`];
        if (Array.isArray(data.breakpoints)) {
            for (const b of data.breakpoints) {
                const badge = b.verified === false ? 'UNVERIFIED' : 'VERIFIED';
                const reason = b.verified === false && b.verificationMessage ? ` — ${b.verificationMessage}` : '';
                lines.push(`  ${b.id} | ${b.file || '?'}:${b.line ?? '?'} [${badge}]${reason}`);
            }
        }
        return lines.join('\n');
    }

    if (command === 'vars' && Array.isArray(data.variables)) {
        if (data.variables.length === 0) return 'No variables in frame.';
        return data.variables
            .map((v) => `${v.name}: ${v.type} = ${v.value}${v.hasChildren ? ' [...]' : ''}`)
            .join('\n');
    }

    if (command === 'stack' && Array.isArray(data.frames)) {
        if (data.frames.length === 0) return 'Empty stack trace.';
        return data.frames
            .map((f) => {
                const mark = f.isCurrent ? '>' : ' ';
                const loc = f.file ? `${f.file}:${f.line ?? '?'}` : '(external)';
                const fn = [f.className, f.methodName].filter(Boolean).join('.');
                return `${mark}#${f.index} ${fn || '<unknown>'} @ ${loc}`;
            })
            .join('\n');
    }

    if (command === 'console' && typeof data.output === 'string') {
        const meta = `lines ${data.startLine}-${data.endLine}/${data.totalLines}${data.hasMore ? ' (more)' : ''}${data.truncated ? ' [truncated]' : ''}`;
        return data.output ? `${meta}\n${data.output}` : `${meta}\n(empty)`;
    }

    if (command === 'eval' && data.result) {
        const r = data.result;
        if (r.error) return `Error: ${r.error}`;
        return `${r.expression} => (${r.type}) ${r.value}`;
    }

    if ((command === 'status' || command === 'wait') && data.sessionId) {
        const parts = [];
        if (data.waitResult) parts.push(`wait=${data.waitResult} (${data.message})`);
        parts.push(`session=${data.sessionId} name=${data.name} state=${data.state}`);
        if (data.currentLocation) {
            parts.push(`at ${data.currentLocation.file || '?'}:${data.currentLocation.line || '?'} (${data.currentLocation.methodName || ''})`);
        }
        if (Array.isArray(data.variables) && data.variables.length > 0) {
            parts.push('vars:');
            for (const v of data.variables) {
                parts.push(`  ${v.name}: ${v.type} = ${v.value}`);
            }
        }
        if (Array.isArray(data.stackTrace) && data.stackTrace.length > 0) {
            parts.push('stack:');
            for (const f of data.stackTrace) {
                parts.push(`  #${f.index} ${f.methodName || '<unknown>'} @ ${f.file || '?'}:${f.line ?? '?'}`);
            }
        }
        if (data.sourceContext?.lines) {
            parts.push('source:');
            for (const line of data.sourceContext.lines) {
                const mark = line.isCurrent ? '>' : ' ';
                parts.push(`  ${mark}${line.line}: ${line.text}`);
            }
        }
        return parts.join('\n');
    }

    return JSON.stringify(data, null, 2);
}

package com.github.hechtcarmel.jetbrainsdebuggermcpplugin.server

import com.github.hechtcarmel.jetbrainsdebuggermcpplugin.McpConstants
import com.github.hechtcarmel.jetbrainsdebuggermcpplugin.mcp.McpToolBridge
import com.github.hechtcarmel.jetbrainsdebuggermcpplugin.settings.McpSettings
import com.github.hechtcarmel.jetbrainsdebuggermcpplugin.tools.McpTool
import com.github.hechtcarmel.jetbrainsdebuggermcpplugin.tools.ToolRegistry
import com.github.hechtcarmel.jetbrainsdebuggermcpplugin.tools.ToolResult
import com.github.hechtcarmel.jetbrainsdebuggermcpplugin.util.IdeProductInfo
import com.intellij.openapi.Disposable
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.ProjectManager
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.net.BindException
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * 基于 JDK 内置 HttpServer 的轻量调试桥 HTTP 服务，零外部 HTTP/MCP 依赖。
 */
class DebuggerHttpServer(
    private val port: Int,
    private val host: String = McpConstants.DEFAULT_SERVER_HOST,
    private val toolRegistry: ToolRegistry,
    private val bridgeExecutor: suspend (McpTool, JsonObject) -> ToolResult,
    private val disabledToolsProvider: () -> Set<String> = { McpSettings.getInstance().disabledTools },
    private val openProjectsProvider: () -> List<Pair<String, String>> = { resolveOpenProjects() },
    private val ideNameProvider: () -> String = { IdeProductInfo.getIdeDisplayName() },
) : Disposable {

    constructor(
        port: Int,
        host: String = McpConstants.DEFAULT_SERVER_HOST,
        toolRegistry: ToolRegistry,
        bridge: McpToolBridge,
    ) : this(
        port = port,
        host = host,
        toolRegistry = toolRegistry,
        bridgeExecutor = { tool, args -> bridge.invoke(tool, args) },
    )

    private var server: HttpServer? = null
    private var executor: ExecutorService? = null

    companion object {
        private val LOG = logger<DebuggerHttpServer>()
        private val JSON = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = false }

        private fun resolveOpenProjects(): List<Pair<String, String>> {
            return ProjectManager.getInstance().openProjects
                .filter { !it.isDefault }
                .map { it.name to (it.basePath ?: "") }
        }
    }

    sealed class StartResult {
        data object Success : StartResult()
        data class PortInUse(val port: Int) : StartResult()
        data class Error(val message: String, val cause: Throwable? = null) : StartResult()
    }

    fun start(): StartResult {
        return try {
            val httpServer = HttpServer.create(InetSocketAddress(host, port), 0)
            val pool = Executors.newCachedThreadPool { runnable ->
                Thread(runnable, "rider-debugger-http").apply { isDaemon = true }
            }
            httpServer.executor = pool
            httpServer.createContext(McpConstants.HEALTH_PATH) { handleWithGuard(it, ::handleHealth) }
            httpServer.createContext(McpConstants.TOOLS_PATH) { handleWithGuard(it, ::handleTools) }
            httpServer.createContext(McpConstants.CALL_PATH) { handleWithGuard(it, ::handleCall) }
            httpServer.start()
            server = httpServer
            executor = pool
            LOG.info("Debugger HTTP Bridge started on http://$host:$port")
            StartResult.Success
        } catch (e: BindException) {
            LOG.warn("Port $port is already in use", e)
            StartResult.PortInUse(port)
        } catch (e: Exception) {
            LOG.error("Failed to start Debugger HTTP Bridge", e)
            StartResult.Error(e.message ?: "Unknown error", e)
        }
    }

    fun stop() {
        try {
            server?.stop(0)
            server = null
            executor?.shutdownNow()
            executor = null
            LOG.info("Debugger HTTP Bridge stopped")
        } catch (e: Exception) {
            LOG.warn("Error stopping Debugger HTTP Bridge", e)
        }
    }

    fun isRunning(): Boolean = server != null

    override fun dispose() = stop()

    private fun handleWithGuard(exchange: HttpExchange, handler: (HttpExchange) -> Unit) {
        try {
            val origin = exchange.requestHeaders.getFirst("Origin")
            if (exchange.requestMethod.equals("OPTIONS", ignoreCase = true)) {
                if (origin.isNullOrBlank() || !McpOriginGuard.isAllowedOrigin(origin)) {
                    sendJson(exchange, 403, buildErrorPayload("origin_not_allowed", "Origin not allowed"))
                    return
                }
                applyCorsHeaders(exchange, origin)
                exchange.responseHeaders.set("Access-Control-Allow-Methods", "GET, POST, OPTIONS")
                exchange.responseHeaders.set("Access-Control-Allow-Headers", "Content-Type")
                exchange.sendResponseHeaders(204, -1)
                exchange.close()
                return
            }

            if (origin != null) {
                if (!McpOriginGuard.isAllowedOrigin(origin)) {
                    LOG.warn("Rejected HTTP request with invalid Origin header: $origin")
                    sendJson(exchange, 403, buildErrorPayload("origin_not_allowed", "Origin not allowed"))
                    return
                }
                applyCorsHeaders(exchange, origin)
            }

            handler(exchange)
        } catch (e: Exception) {
            LOG.error("Unhandled HTTP request error", e)
            runCatching {
                sendJson(exchange, 500, buildErrorPayload("internal_error", e.message ?: "Internal server error"))
            }
        }
    }

    private fun handleHealth(exchange: HttpExchange) {
        if (!exchange.requestMethod.equals("GET", ignoreCase = true)) {
            sendJson(exchange, 405, buildErrorPayload("method_not_allowed", "Use GET /health"))
            return
        }

        val projects = openProjectsProvider()
        val payload = buildJsonObject {
            put("ok", true)
            put("name", McpConstants.PLUGIN_NAME)
            put("version", McpConstants.SERVER_VERSION)
            put("ide", ideNameProvider())
            put("host", host)
            put("port", port)
            put("toolCount", toolRegistry.getToolCount())
            put("projects", buildJsonArray {
                projects.forEach { (name, basePath) ->
                    addJsonObject {
                        put("name", name)
                        put("basePath", basePath)
                    }
                }
            })
        }
        sendJson(exchange, 200, payload)
    }

    private fun handleTools(exchange: HttpExchange) {
        if (!exchange.requestMethod.equals("GET", ignoreCase = true)) {
            sendJson(exchange, 405, buildErrorPayload("method_not_allowed", "Use GET /tools"))
            return
        }

        val disabled = disabledToolsProvider()
        val tools = toolRegistry.getAllTools().sortedBy { it.name }
        val payload = buildJsonObject {
            put("ok", true)
            put("tools", buildJsonArray {
                tools.forEach { tool ->
                    addJsonObject {
                        put("name", tool.name)
                        put("description", tool.description)
                        put("enabled", tool.name !in disabled)
                        put("inputSchema", tool.inputSchema)
                    }
                }
            })
        }
        sendJson(exchange, 200, payload)
    }

    private fun handleCall(exchange: HttpExchange) {
        if (!exchange.requestMethod.equals("POST", ignoreCase = true)) {
            sendJson(exchange, 405, buildErrorPayload("method_not_allowed", "Use POST /call/{toolName} or POST /call"))
            return
        }

        val rawBody = exchange.requestBody.readBytes().toString(StandardCharsets.UTF_8).trim()
        val bodyObj = if (rawBody.isEmpty()) {
            JsonObject(emptyMap())
        } else {
            val parsed = try {
                JSON.parseToJsonElement(rawBody)
            } catch (e: Exception) {
                sendJson(exchange, 400, buildErrorPayload("invalid_json", "Invalid JSON body: ${e.message}"))
                return
            }
            if (parsed !is JsonObject) {
                sendJson(exchange, 400, buildErrorPayload("invalid_json", "JSON body must be an object"))
                return
            }
            parsed
        }

        val requestPath = exchange.requestURI.rawPath ?: ""
        val pathToolName = when {
            requestPath == McpConstants.CALL_PATH || requestPath == "${McpConstants.CALL_PATH}/" -> null
            requestPath.startsWith("${McpConstants.CALL_PATH}/") -> {
                val encoded = requestPath.removePrefix("${McpConstants.CALL_PATH}/").trim('/')
                if (encoded.isEmpty()) null else URLDecoder.decode(encoded, StandardCharsets.UTF_8)
            }
            else -> null
        }

        val toolName: String
        val arguments: JsonObject
        if (pathToolName != null) {
            toolName = pathToolName
            arguments = bodyObj
        } else {
            val requestedTool = bodyObj["tool"]?.jsonPrimitive?.contentOrNull
            if (requestedTool.isNullOrBlank()) {
                sendJson(exchange, 400, buildErrorPayload("missing_tool", "Specify tool name in /call/{toolName} or body.tool"))
                return
            }
            toolName = requestedTool
            val argsElem = bodyObj["args"]
            if (argsElem != null && argsElem !is JsonObject) {
                sendJson(exchange, 400, buildErrorPayload("invalid_args", "body.args must be a JSON object"))
                return
            }
            arguments = argsElem?.jsonObject ?: JsonObject(emptyMap())
        }

        val tool = toolRegistry.getTool(toolName)
        if (tool == null) {
            sendJson(exchange, 404, buildErrorPayload("tool_not_found", "Unknown tool: $toolName"))
            return
        }
        if (toolName in disabledToolsProvider()) {
            sendJson(exchange, 403, buildErrorPayload("tool_disabled", "Tool is disabled in settings: $toolName"))
            return
        }

        val startedAt = System.currentTimeMillis()
        val result = runBlocking { bridgeExecutor(tool, arguments) }
        val durationMs = System.currentTimeMillis() - startedAt
        val response = buildJsonObject {
            put("ok", !result.isError)
            put("tool", toolName)
            put("durationMs", durationMs)
            if (result.isError) {
                put("error", result.text)
            } else {
                put("text", result.text)
                result.data?.let { put("data", it) }
            }
        }
        sendJson(exchange, 200, response)
    }

    private fun applyCorsHeaders(exchange: HttpExchange, origin: String) {
        exchange.responseHeaders.set("Access-Control-Allow-Origin", origin)
        exchange.responseHeaders.set("Vary", "Origin")
    }

    private fun buildErrorPayload(code: String, message: String): JsonObject = buildJsonObject {
        put("ok", false)
        put("code", JsonPrimitive(code))
        put("error", JsonPrimitive(message))
    }

    private fun sendJson(exchange: HttpExchange, statusCode: Int, payload: JsonObject) {
        val bytes = JSON.encodeToString(JsonObject.serializer(), payload).toByteArray(StandardCharsets.UTF_8)
        exchange.responseHeaders.set("Content-Type", "application/json; charset=utf-8")
        exchange.sendResponseHeaders(statusCode, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
        exchange.close()
    }
}

package com.github.hechtcarmel.jetbrainsdebuggermcpplugin.server

import com.github.hechtcarmel.jetbrainsdebuggermcpplugin.tools.McpTool
import com.github.hechtcarmel.jetbrainsdebuggermcpplugin.tools.ToolRegistry
import com.github.hechtcarmel.jetbrainsdebuggermcpplugin.tools.ToolResult
import com.intellij.openapi.project.Project
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.Socket
import java.net.URI

class DebuggerHttpServerTest {

    private fun startServer(disabled: Set<String> = emptySet()): Pair<Int, DebuggerHttpServer> {
        val port = ServerSocket(0).use { it.localPort }
        val registry = ToolRegistry()
        registry.register(object : McpTool {
            override val name = "echo_tool"
            override val description = "Echoes input arguments"
            override val inputSchema = buildJsonObject { put("type", "object") }
            override suspend fun execute(project: Project, arguments: JsonObject): ToolResult =
                ToolResult(text = "unreachable", isError = false)
        })

        val server = DebuggerHttpServer(
            port = port,
            host = "127.0.0.1",
            toolRegistry = registry,
            bridgeExecutor = { tool, args ->
                if (args["fail"]?.jsonPrimitive?.boolean == true) {
                    ToolResult(text = "failed on purpose", isError = true)
                } else {
                    ToolResult(text = "ok:${tool.name}", isError = false, data = args)
                }
            },
            disabledToolsProvider = { disabled },
            openProjectsProvider = { listOf("musedash2" to "C:/MyApp-Pero/UnityProjects/musedash2") },
            ideNameProvider = { "Rider" },
        )
        assertTrue(server.start() is DebuggerHttpServer.StartResult.Success)
        return port to server
    }

    private fun request(
        port: Int,
        method: String,
        path: String,
        body: String? = null
    ): Pair<Int, JsonObject> {
        val conn = (URI.create("http://127.0.0.1:$port$path").toURL().openConnection() as HttpURLConnection).apply {
            requestMethod = method
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
        }
        val code = conn.responseCode
        val stream = if (code >= 400) conn.errorStream else conn.inputStream
        val text = stream?.bufferedReader()?.readText().orEmpty()
        conn.disconnect()
        return code to Json.parseToJsonElement(text).jsonObject
    }

    private fun rawGet(port: Int, path: String, origin: String): String {
        Socket("127.0.0.1", port).use { socket ->
            val req = "GET $path HTTP/1.1\r\n" +
                "Host: 127.0.0.1:$port\r\n" +
                "Origin: $origin\r\n" +
                "Connection: close\r\n\r\n"
            socket.getOutputStream().write(req.toByteArray(Charsets.US_ASCII))
            socket.getOutputStream().flush()
            return socket.getInputStream().bufferedReader(Charsets.UTF_8).readText()
        }
    }

    @Test
    fun `health and tools endpoints return bridge metadata`() {
        val (port, server) = startServer(disabled = setOf("echo_tool"))
        try {
            val (hCode, health) = request(port, "GET", "/health")
            assertEquals(200, hCode)
            assertTrue(health["ok"]!!.jsonPrimitive.boolean)
            assertEquals("Rider", health["ide"]!!.jsonPrimitive.content)
            assertEquals(1, health["projects"]!!.jsonArray.size)

            val (tCode, tools) = request(port, "GET", "/tools")
            assertEquals(200, tCode)
            val first = tools["tools"]!!.jsonArray.first().jsonObject
            assertEquals("echo_tool", first["name"]!!.jsonPrimitive.content)
            assertFalse(first["enabled"]!!.jsonPrimitive.boolean)
        } finally {
            server.stop()
        }
    }

    @Test
    fun `call endpoint dispatches tool and enforces origin and error codes`() {
        val (port, server) = startServer()
        try {
            val (okCode, okBody) = request(port, "POST", "/call/echo_tool", """{"line":42}""")
            assertEquals(200, okCode)
            assertTrue(okBody["ok"]!!.jsonPrimitive.boolean)
            assertEquals("42", okBody["data"]!!.jsonObject["line"]!!.jsonPrimitive.content)

            val (errCode, errBody) = request(port, "POST", "/call", """{"tool":"echo_tool","args":{"fail":true}}""")
            assertEquals(200, errCode)
            assertFalse(errBody["ok"]!!.jsonPrimitive.boolean)
            assertEquals("failed on purpose", errBody["error"]!!.jsonPrimitive.content)

            val (missingCode, _) = request(port, "POST", "/call/no_such_tool", "{}")
            assertEquals(404, missingCode)

            val (badJsonCode, _) = request(port, "POST", "/call/echo_tool", "{bad")
            assertEquals(400, badJsonCode)

            val blockedResp = rawGet(port, "/health", "https://evil.example.com")
            assertTrue(blockedResp.startsWith("HTTP/1.1 403"))
            assertTrue(blockedResp.contains("origin_not_allowed"))

            val allowedResp = rawGet(port, "/health", "http://localhost:5173")
            assertTrue(allowedResp.startsWith("HTTP/1.1 200"))
            assertTrue(allowedResp.contains("Access-Control-Allow-Origin: http://localhost:5173", ignoreCase = true))
        } finally {
            server.stop()
        }
    }
}

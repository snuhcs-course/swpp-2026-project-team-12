package kr.talkdock.app.data

import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.net.InetSocketAddress

class TelemetryTest {
    @After fun cleanup() { Telemetry.sink = null; Telemetry.mode(null) }

    @Test fun screenModeIsAttachedToEveryEventOnceKnown() {
        val records = mutableListOf<Map<String, Any>>()
        Telemetry.sink = { _, fields -> records.add(fields) }
        Telemetry.mode(null)
        Telemetry.event("feature_stage", mapOf("stage" to "before_sign_in"))
        assertFalse(records.last().containsKey("elder_mode"))
        Telemetry.mode(true)
        val operation = Telemetry.start("tutorial")
        operation.stage("elder_listen")
        assertEquals(listOf(true, true), records.takeLast(2).map { it["elder_mode"] })
        Telemetry.mode(false)
        Telemetry.screen("home")
        assertEquals(false, records.last()["elder_mode"])
        // A caller cannot override the mode through its own fields.
        Telemetry.event("feature_stage", mapOf("stage" to "x", "elder_mode" to true))
        assertEquals(false, records.last()["elder_mode"])
    }

    @Test fun recentEventsForBugReportsKeepOnlyAllowedFieldsAndTheLastForty() {
        repeat(45) { index -> Telemetry.event("api_result", mapOf("route" to "/api/posts/", "http_status" to 500 + index,
            "message" to "PRIVATE exception text")) }
        val recent = Telemetry.recentEvents()
        assertEquals(40, recent.size)
        assertEquals(544, recent.last()["http_status"])
        assertTrue(recent.all { it["name"] == "api_result" && "message" !in it && it["at"] is Long })
    }

    @Test fun bugReportIsOneMultipartRequestWithTheScreenshotOnlyWhenGiven() {
        val bodies = mutableListOf<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/api/reports/") { exchange ->
            bodies.add(exchange.requestBody.readBytes().toString(Charsets.ISO_8859_1))
            val body = "{\"id\":7}".toByteArray()
            exchange.sendResponseHeaders(201, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val client = ApiClient(baseUrl = "http://127.0.0.1:${server.address.port}/api/")
            val context = org.json.JSONObject().put("screen", "home")
            assertEquals(7, client.report("멈춰요", context, null).getInt("id"))
            val shot = java.io.File.createTempFile("shot", ".jpg").apply { writeBytes(byteArrayOf(1, 2, 3)); deleteOnExit() }
            client.report("멈춰요", context, shot)
            assertTrue(bodies[0].contains("name=\"context\"") && !bodies[0].contains("name=\"screenshot\""))
            assertTrue(bodies[1].contains("name=\"screenshot\"; filename=\"screen.jpg\""))
        } finally {
            server.stop(0)
        }
    }

    @Test fun retriesKeepOperationAndCountHttpAttemptsWithoutContent() {
        val records = mutableListOf<Pair<String, Map<String, Any>>>()
        Telemetry.sink = { name, fields -> records.add(name to fields) }
        val observedIds = mutableListOf<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/api/posts/") { exchange ->
            observedIds.add(exchange.requestHeaders.getFirst("X-Operation-ID"))
            exchange.responseHeaders.add("X-Request-ID", "server-request-${observedIds.size}")
            val body = "{\"text\":\"PRIVATE family text\"}".toByteArray()
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val operation = Telemetry.start("photo_post")
            val client = ApiClient("PRIVATE-token", "http://127.0.0.1:${server.address.port}/api/").tracked(operation)
            repeat(3) { client.request("posts/?query=PRIVATE") }
            assertEquals(listOf(operation.id, operation.id, operation.id), observedIds)
            assertEquals(1, records.count { it.first == "feature_used" })
            val attempts = records.filter { it.first == "api_result" }.map { it.second }
            assertEquals(listOf(1,2,3), attempts.map { it["attempt"] })
            assertEquals("server-request-3", attempts.last()["request_id"])
            assertTrue(attempts.all { it["result"] == "success" })
            assertFalse(records.toString().contains("PRIVATE"))
        } finally { server.stop(0) }
    }

    @Test fun failedHttpAndUnknownFieldsAreReportedSafely() {
        val records = mutableListOf<Map<String, Any>>()
        Telemetry.sink = { _, fields -> records.add(fields) }
        Telemetry.event("feature_stage", mapOf("stage" to "stt", "body" to "PRIVATE", "token" to "PRIVATE"))
        assertFalse(records.last().containsKey("body"))
        assertFalse(records.last().containsKey("token"))
        val server = HttpServer.create(InetSocketAddress("127.0.0.1",0),0)
        server.createContext("/api/posts/") { exchange ->
            val body = "{\"error\":\"PRIVATE message\"}".toByteArray()
            exchange.sendResponseHeaders(503, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val client = ApiClient(baseUrl="http://127.0.0.1:${server.address.port}/api/")
            assertThrows(ApiException::class.java) { client.request("posts/") }
            assertEquals("error", records.last()["result"])
            assertEquals(503, records.last()["http_status"])
            assertFalse(records.toString().contains("PRIVATE"))
        } finally { server.stop(0) }
    }
}

package dev.rodip.meridian

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

fun template() = File("src/main/assets/legacy.json").readText()
fun studio() = Profile.read(File("../examples/studio.json").readBytes())

class TransportTest {
    @Test fun legacyTailScope() {
        assertTrue(validTail("100.65.0.8"))
        for (s in listOf("127.0.0.1", "100.63.255.255", "100.128.0.0", "100.100.1.256",
            "100.99.001.2", "100.64.1", "example.com", "")) assertFalse(validTail(s))
    }

    @Test fun offlineGraphsAndCustomBindings() {
        val p = studio()
        assertTrue(p.sources.isEmpty())
        assertEquals(2, p.graphs.size)
        val state = ScreenData(p)
        val stream = p.graphs.first()
        assertEquals("32 мс", stream.summary.last().render(state.values))
        assertEquals(Health.WARN, state.node(stream.nodes[2]).health)
        assertEquals("1 из 2", state.node(stream.nodes[1]).subtitle)
        assertEquals(listOf("ON"), state.node(stream.edges[2]).active)
        assertEquals(3, p.graphs.last().edges.size)
        val raw = """{"version":2,"title":"New","sources":{"ops":{"url":"https://example.org/stats"}},
         "probes":{"health":{"direct":{"host":"example.org","port":443}}},
         "graphs":[{"id":"a","title":"A","nodes":[{"id":"x","title":"X","probe":"health",
         "metrics":[{"title":"sum","sum":["ops.latency.0","ops.latency.1"],"unit":"ms"}]}]}]}"""
        val plan = Profile.read(raw.toByteArray())
        val record = Reading("direct", data = JSONObject("""{"latency":[11,22]}"""))
        val live = ScreenData(plan, readings = mapOf("ops" to record))
        assertEquals("33 ms", plan.graphs.first().nodes.first().metrics.first().render(live.values))
        for (bad in listOf(raw.replace("https:", "http:"), raw.replace("443", "0"),
            raw.replace("ops.latency.0", "bad.key"), raw.replace("\"probe\":\"health\"", "\"probe\":\"x\""),
            raw + "junk", raw.replace("\"version\":2", "\"version\":7"))) {
            assertThrows(Exception::class.java) { Profile.read(bad.toByteArray()) }
        }
    }

    @Test fun windowsUseCountsNotMeansAndIgnoreMissing() {
        val series = Series("WiFi", "report", "radio", "")
        fun data(rows: String) = JSONObject("""{"report":{"updated":1800000000,"step":30,
            "series":{"radio":{"3600":$rows}}}}""")
        val window = series.window(data("[[1,1,1,0],[0,0,0,0],[39,1,39,39]]"), 3600)!!
        assertEquals(120, window.expected)
        assertEquals(5.0, window.total.loss!!, 0.0001)
        assertEquals(97.5, window.total.availability!!, 0.0001)
        assertNull(window.bins[1].loss)
        assertNull(window.bins[1].availability)
        for (bad in listOf("[]", "[[1,2,1,1]]", "[[1,1,0,1]]", "[[0,0,121,0]]", "[[1,0,null,0]]"))
            assertNull(series.window(data(bad), 3600))
    }

    @Test fun rejectDanglingLinksAndDuplicates() {
        val raw = File("../examples/studio.json").readText()
        for (bad in listOf(raw.replace("\"from\": \"camera\"", "\"from\": \"other\""),
            raw.replace("\"id\": \"sound\"", "\"id\": \"camera\""), raw.replace("\"x\": 1", "\"x\": 0"))) {
            assertThrows(IllegalArgumentException::class.java) { Profile.read(bad.toByteArray()) }
        }
    }

    @Test fun liveViaTailnet() {
        val file = System.getenv("MERIDIAN_TAIL_PROFILE")
        assumeTrue(file != null)
        val profile = Profile.read(File(file!!).readBytes(), ::template)
        val result = kotlinx.coroutines.runBlocking { Network(profile).read("TAIL").getValue("api") }
        assertEquals(result.error, "TAIL", result.mode)
        assertTrue(result.address in profile.sources.single().addresses.getValue("TAIL"))
        val data = result.data!!
        assertNotNull(data.resolve("clients.0.ip"))
        assertNotNull(data.resolve("ipv4.wgts.ready"))
        val state = ScreenData(profile, readings = mapOf("api" to result))
        for (series in profile.graphs.single().sla) for (seconds in listOf(3600,86400,604800)) {
            assertTrue(series.window(state.values, seconds)!!.total.sent > 0)
        }
    }

    @Test fun migrationAndLocalForward() {
        val file = System.getenv("MERIDIAN_PROFILE")
        assumeTrue(file != null)
        val bytes = File(file!!).readBytes()
        val profile = Profile.read(bytes, ::template)
        val source = profile.sources.single()
        assertEquals(listOf("AWG","TAIL"), profile.paths(AUTO).map { it.id })
        assertEquals("TAIL", profile.defaultMode)
        assertEquals("100.71.87.116", profile.probes.getValue("pleada").getValue("TAIL").host)
        val fields = JSONObject(String(bytes))
        fields.put("tailscale", "192.168.0.10")
        assertThrows(IllegalArgumentException::class.java) { Profile.read(fields.toString().toByteArray(), ::template) }
        fields.remove("tailscale")
        fields.remove("tailscale6")
        assertEquals("AWG", Profile.read(fields.toString().toByteArray(), ::template).modes.single().id)
        val result = Gateway(source, 2200).request("127.0.0.1", 19844)
        assertNotNull(result.resolve("hosts.bridge"))
        assertNotNull(result.resolve("clients"))
        assertNotNull(result.resolve("ipv4"))
        fields.put("token", "1".repeat(64))
        val wrong = Profile.read(fields.toString().toByteArray(), ::template)
        assertEquals(401, assertThrows(HttpFailure::class.java) {
            Gateway(wrong.sources.single(), 2200).request("127.0.0.1", 19844)
        }.status)
    }
}

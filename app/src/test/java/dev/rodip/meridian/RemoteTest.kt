package dev.rodip.meridian

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class RemoteTest {
    private val starter = Remote.connect("https://agent.example.org:8844", "test-token")
    private fun view(title: String, revision: Char = 'a') = JSONObject("""{
      "title":"Demo","version":1,"revision":"${revision.toString().repeat(64)}",
      "graphs":[{"id":"graph","title":"Map","nodes":[{"id":"x","title":"$title","status":"api._online"}]}]
    }""")

    @Test fun updateOnlyOnRevisionChange() = runBlocking {
        val first = Remote.merge(starter, view("First"))
        val cached = Profile.read(first.document.toByteArray())
        suspend fun update(revision: Char, result: JSONObject): Profile {
            val data = JSONObject().put("topologyRevision", revision.toString().repeat(64))
            return Remote.synchronize(cached, Reading("direct",data=data)) { result }
        }
        assertSame(cached, update('a', JSONObject()))
        assertSame(cached, Remote.synchronize(cached, Reading(error = "offline")) { error("unexpected") })
        val second = update('b', view("New server",'b'))
        assertEquals("New server", second.graphs.single().nodes.single().title)
        assertEquals("First", cached.graphs.single().nodes.single().title)
        assertEquals(starter.sources.single().url, second.sources.single().url)
        assertEquals("test-token", second.sources.single().token)
        val offline = Remote.detach(second)
        assertFalse(offline.linked)
        assertEquals(second.graphs, offline.graphs)
        assertSame(offline, Remote.synchronize(offline, Reading(data=JSONObject())) { error("unexpected") })
    }

    @Test fun rejectNetworkChangesAndInvalidTopology() {
        for (field in listOf("sources","probes","token","url","modes","interval")) {
            assertThrows(IllegalArgumentException::class.java) {
                Remote.merge(starter, view("A").put(field, "fake"))
            }
        }
        val invalid = view("B")
        invalid.getJSONArray("graphs").getJSONObject(0).getJSONArray("nodes").getJSONObject(0).put("probe","untrusted")
        assertThrows(IllegalArgumentException::class.java) { Remote.merge(starter, invalid) }
        assertThrows(IllegalArgumentException::class.java) { Remote.merge(starter, view("A"), "b".repeat(64)) }
        assertTrue(starter.graphs.isEmpty())
        for (bad in listOf("http://insecure.example","https://user:pass@example.org",
            "https://example.org/other","https://example.org/?token=test")) {
            assertThrows(IllegalArgumentException::class.java) { Remote.connect(bad,"x") }
        }
    }

    @Test fun liveTopologyAndLongPeriods() {
        val file = System.getenv("MERIDIAN_LINK_PROFILE")
        assumeTrue(file != null)
        val input = Profile.read(File(file!!).readBytes())
        val client = Network(input)
        val source = input.sources.single()
        assertTrue(input.linked && input.graphs.isEmpty())
        runBlocking {
            val live = client.read("TAIL")
            val reading = live.getValue("api")
            assertNotNull(reading.error, reading.data)
            val linked = Remote.synchronize(input, reading) { client.topology("TAIL") }
            assertEquals(2, linked.graphs.size)
            val state = ScreenData(linked, readings = live)
            val agent = linked.graphs.last()
            for (s in agent.sla) {
                for (period in listOf(3600,86400,604800,2592000,7776000)) {
                    assertTrue(s.window(state.values,period)!!.total.sent > 0)
                }
            }
            assertEquals(source.addresses, linked.sources.single().addresses)
            assertNotNull(state.values.resolve("api.probes.amz31_ipv4.updated"))
            assertTrue(linked.document.length < PROFILE_LIMIT)
        }
    }

    @Test fun liveRevisionSwitch() {
        val path = System.getenv("MERIDIAN_SYNC_FIXTURE")
        assumeTrue(path != null)
        val file = File(path!!)
        val initial = Profile.read(file.readBytes())
        val network = Network(initial)
        runBlocking {
            val first = Remote.merge(initial, network.topology(initial.defaultMode))
            assertEquals(1, first.graphs.single().nodes.size)
            val dir = file.parentFile
            File(dir, "changed.json").copyTo(File(dir, "agent.json"), overwrite = true)
            val readings = network.read(initial.defaultMode)
            val updated = Remote.synchronize(first, readings.getValue("api")) {
                network.topology(initial.defaultMode)
            }
            assertNotEquals(first.revision, updated.revision)
            val state = ScreenData(updated, readings = readings)
            val node = updated.graphs.single().nodes.last()
            assertEquals("new_node", node.id)
            assertEquals(Health.UP, state.node(node).health)
            assertTrue(state.node(node).subtitle.endsWith("мс"))
            assertSame(updated, Remote.synchronize(updated, readings.getValue("api")) { error("duplicate request") })
        }
    }
}

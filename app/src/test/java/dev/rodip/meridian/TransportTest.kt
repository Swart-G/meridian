package dev.rodip.meridian

import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class TransportTest {
    @Test fun pathsDoNotContactArbitraryHosts() {
        val tail = "100.65.0.8"
        assertTrue(validTail(tail))
        for (s in listOf("127.0.0.1", "100.63.255.255", "100.128.0.0", "100.100.1.256",
            "100.99.001.2", "100.64.1", "example.com", "")) assertFalse(validTail(s))
        assertEquals(listOf(Access.AWG), Routes(Access.AUTO).paths())
        assertEquals(listOf(Access.AWG, Access.TAIL), Routes(Access.AUTO, tail).paths())
        assertEquals(listOf(Access.TAIL), Routes(Access.TAIL, tail).paths())
        assertThrows(IllegalArgumentException::class.java) { Routes(Access.TAIL) }
        assertEquals(listOf("192.168.192.1", "192.168.192.150", "192.168.192.9"),
            targets(Access.AWG).map { it.ip })
        assertEquals("100.71.87.116", targets(Access.TAIL).single().ip)
    }

    @Test fun liveViaTailnet() {
        val file = System.getenv("MERIDIAN_TAIL_PROFILE")
        assumeTrue(file != null)
        val profile = Profile.read(File(file!!).readBytes())
        val result = kotlinx.coroutines.runBlocking {
            Gateway(profile).fetch(Routes(Access.TAIL, profile.tail))
        }
        assertEquals(result.error, Access.TAIL, result.path)
        assertTrue(result.address in listOf(profile.tail6, profile.tail))
        assertNotNull(result.data?.peers)
        assertNotNull(result.data?.transit?.ipv4?.checks?.get("wgts"))
    }

    @Test fun liveThroughLocalForward() {
        val file = System.getenv("MERIDIAN_PROFILE")
        assumeTrue(file != null)
        val bytes = File(file!!).readBytes()
        val profile = Profile.read(bytes)
        val fields = org.json.JSONObject(String(bytes))
        assertEquals(fields.optString("tailscale", ""), profile.tail)
        fields.put("tailscale", "192.168.0.10")
        assertThrows(IllegalArgumentException::class.java) { Profile.read(fields.toString().toByteArray()) }
        val result = Gateway(profile).request("127.0.0.1", 19844)
        assertNotNull(result.bridge)
        assertNotNull(result.peers)
        assertNotNull(result.transit?.ipv4)
        val wrong = Profile.read(String(bytes).replace(profile.token, "1".repeat(64)).toByteArray())
        assertEquals(401, assertThrows(HttpFailure::class.java) {
            Gateway(wrong).request("127.0.0.1", 19844)
        }.status)
    }
}

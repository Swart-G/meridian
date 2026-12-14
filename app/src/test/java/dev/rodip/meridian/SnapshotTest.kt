package dev.rodip.meridian

import org.junit.Assert.*
import org.junit.Test

class SnapshotTest {
    private val now = 1_800_000_000L
    private val peer = """{"ip":"10.78.0.2","handshake":${now - 180},"rx":9000000000,"tx":0}"""
    private val host = """{"uptime":20,"load1":0.2,"cores":2,"memTotal":77,"memUsed":7,
        "diskTotal":60000000000,"diskUsed":30000000000}"""
    private val transit = """{
        "updated":$now,"order":["wgwss","amz31"],
        "ipv4":{"updated":$now,"active":"amz31","rust_active":"wgwss","switches":5,
            "checks":[{"p95_ms":null}, {"state":"healthy","rtt_ms":41.2,"p95_ms":45,
              "loss_pct":0,"jitter_ms":1.2,"ttfb_ms":210,"handshake_age_seconds":40,
              "https_ok":false,"ready":true,"samples":29,"dns_ms":2}]},
        "ipv6":{"updated":${now - 60},"active":"block"},
        "links":[{"rx_bps":20.5},{"rx_bps":2400,"tx_bps":3200}]
    }"""

    private fun parse(fields: String, updated: Long = now) =
        Snapshot.parse("""{"version":1,"updated":$updated,$fields}""", now)

    @Test fun preservesCountersAndDirection() {
        val data = parse(""""hosts":{"bridge":$host},"peers":[$peer]""")
        assertEquals(Host(20, 0.2, 2, 77, 7, 60000000000L, 30000000000L), data.bridge)
        assertEquals(Peer("10.78.0.2", now - 180, 9000000000L, 0), data.peers!!.single())
        assertNull(data.transit)
    }

    @Test fun peerActivityBoundaries() {
        val sample = Peer("10.78.0.2", now - 180, 0, 0)
        assertTrue(sample.active(now))
        assertTrue(sample.active(sample.handshake))
        assertFalse(sample.active(now + 1))
        assertFalse(sample.active(sample.handshake - 1))
        assertFalse(sample.copy(handshake = 0).active(60))
    }

    @Test fun unknownAndEmptyReportsDiffer() {
        assertNull(parse(""""hosts":{}""").peers)
        assertEquals(emptyList<Peer>(), parse(""""peers":[]""").peers)
        for (invalid in listOf("$peer,$peer", peer.replace("10.78", "10.79"),
                peer.replace("9000000000", "0.5"), "{}", "null")) {
            assertNull(parse(""""peers":[$invalid]""").peers)
        }
        assertNull(parse(""""hosts":{"bridge":${host.replace("77", "3")}}""").bridge)
    }

    @Test fun rejectsUnknownVersionAndOutOfWindowSnapshots() {
        assertThrows(IllegalArgumentException::class.java) {
            Snapshot.parse("""{"version":2,"updated":$now}""", now)
        }
        for (sign in listOf(-1, 1)) {
            assertEquals(now + sign * 45, parse(""""hosts":{}""", now + sign * 45).updated)
            assertThrows(StaleSnapshotException::class.java) {
                parse(""""hosts":{}""", now + sign * 46)
            }
        }
    }

    @Test fun respectsDeclaredOrderAndInstalledRoute() {
        val data = parse(""""transit":$transit""").transit!!
        assertEquals(Rates(20.5, null), data.links["wgwss"])
        assertEquals(Rates(2400.0, 3200.0), data.links["amz31"])
        val ipv4 = data.ipv4!!
        assertEquals("amz31", ipv4.active)
        assertEquals(5L, ipv4.switches)
        assertEquals(Check("healthy", 41.2, 45.0, 0.0, 1.2, 210.0, 40, false, true, 29, 2.0),
            ipv4.checks["amz31"])
        assertNull(ipv4.checks["wgwss"]!!.p95)
        assertEquals(Family("block", null, emptyMap()), data.ipv6)
    }

    @Test fun staleSectionsAreIndependent() {
        val old = transit.replaceFirst(now.toString(), (now - 61).toString())
        assertNull(parse(""""transit":$old""").transit)
        val stale6 = transit.replace((now - 60).toString(), (now - 61).toString())
        val data = parse(""""transit":$stale6""").transit!!
        assertNull(data.ipv6)
        assertNotNull(data.ipv4)
    }

    @Test fun invalidPathsAndLabelsDoNotGetGuessed() {
        for (bad in listOf("amz31", "unknown")) {
            val duplicate = transit.replaceFirst("wgwss", bad)
            assertNull(parse(""""transit":$duplicate""").transit)
        }
        val invalid = transit.replace("block", "unexpected")
            .replace(""""loss_pct":0""", """"loss_pct":101""")
            .replace(""""ready":true""", """"ready":"true"""")
        val data = parse(""""transit":$invalid""").transit!!
        assertNull(data.ipv6)
        val check = data.ipv4!!.checks.getValue("amz31")
        assertNull(check.loss)
        assertNull(check.ready)
        assertEquals(41.2, check.rtt)
    }

    @Test fun thirdRoutePreservesBothRustChecks() {
        val status = transit.replace("\"block\"", """"wgts","tailscale":{"ready":true,"ttfb_ms":220}""")
        val family = parse(""""transit":$status""").transit!!.ipv6!!
        assertEquals("wgts", family.active)
        assertEquals(true, family.checks["wgts"]?.ready)
        assertEquals(220.0, family.checks["wgts"]?.ttfb)
    }
}

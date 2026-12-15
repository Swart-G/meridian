"""Offline checks for collect.py. All samples, AWG and nft results are synthetic."""

import json
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

if __package__:
    from . import collect, agent
else:
    import collect, agent


CONFIG = agent.load(Path(__file__).parent / "bridge/agent.json")
TRANSIT = CONFIG["collectors"][2]
NOW = 1_800_000_000
HOST = dict(uptime=800, load1=0.25, cores=4, memTotal=4096, memUsed=1024, diskTotal=8000, diskUsed=800)
REPORTS = {
    "allowed-ips": ("hidden-a\t10.78.0.150/32\n"
                    "hidden-b\t10.78.0.33/32 fd77:78::21/128 192.168.192.0/24 172.30.50.2/32\n"
                    "hidden-c\t0.0.0.0/0 ::/0\n"
                    "hidden-d\t10.78.0.5/32, fd77:78::5/128\n"
                    "hidden-e\t203.0.113.1/32\n"),
    "latest-handshakes": f"hidden-a\t{NOW - 33}\nhidden-b\t0\nhidden-d\t{NOW - 1}\n",
    "transfer": "hidden-a\t2\t3\nhidden-b\t1\t8\nhidden-d\t9000000000\t1\n",
}


def transport():
    check = {"state": "healthy", "rtt_ms": 31.4, "loss_pct": 0.0, "route_ok": True,
             "handshake_age_seconds": 18, "expected_exit": None, "reason": "hidden"}
    return {
        "updated": NOW, "order": ["amz31", "wgwss"],
        "ipv4": {"active": "amz31", "rust_active": "wgwss", "switches": 8, "updated": NOW,
                 "checks": [check, {"ready": False, "p95_ms": None}]},
        "ipv6": {"active": "block", "updated": NOW, "checks": [{}, {}]},
        "links": [{"rx_bps": 88.25, "tx_bps": 7.5, "address": "hidden"}, {}],
        "unexpected": "hidden",
    }


class ProbeTest(unittest.TestCase):
    def probe(self, reports=REPORTS):
        def awg(command, **kwargs):
            self.assertEqual(command[:3], ["/usr/bin/awg", "show", "awg0"])
            self.assertGreater(kwargs["timeout"], 0)
            return reports[command[3]]

        files = {
            "/proc/meminfo": "MemTotal: 4 kB\nMemFree: 1 kB\nMemAvailable: 3 kB\n",
            "/proc/uptime": "800.5 1200.4",
            "/run/transit31/status.json": json.dumps(transport()),
        }
        with patch.object(Path, "read_text", lambda path: files[str(path)]), \
             patch("os.getloadavg", return_value=(0.25, 0.0, 0.0)), patch("os.cpu_count", return_value=4), \
             patch("shutil.disk_usage") as disk, \
             patch("time.time", return_value=NOW), \
             patch("subprocess.check_output", side_effect=awg) as command:
            disk.return_value.total, disk.return_value.used = 8000, 800
            sample = collect.collect(CONFIG)
        self.assertEqual(command.call_count, 3)
        self.assertNotIn("hidden", json.dumps(sample))
        return sample

    def test_wgts_active(self):
        raw = transport()
        raw["route_order"] = ["amz31", "wgwss", "wgts"]
        raw["ipv6"].update(active="wgts", tailscale={"ready": True, "reason": "hidden"})
        result = collect.transit_stats(raw, NOW, TRANSIT)
        self.assertEqual(result["ipv6"]["active"], "wgts")
        self.assertEqual(result["ipv6"]["tailscale"], {"ready": True})
        self.assertEqual(len(result["ipv6"]["checks"]), 2)

    def test_complete_bridge(self):
        sample = self.probe()
        self.assertEqual(sample["hosts"], {"bridge": HOST})
        self.assertEqual(sample["updated"], NOW)
        self.assertEqual(sample["version"], 1)
        peers = sample["peers"]
        self.assertEqual([p["ip"] for p in peers], ["10.78.0.5", "10.78.0.33", "10.78.0.150"])
        self.assertEqual(peers[0]["rx"], 9000000000)
        self.assertEqual(peers[1]["handshake"], 0)
        self.assertEqual(peers[2]["tx"], 3)
        status = sample["transit"]
        self.assertEqual(status["ipv4"]["active"], "amz31")
        self.assertEqual(status["ipv6"]["active"], "block")
        self.assertEqual(status["ipv4"]["switches"], 8)
        self.assertEqual(status["ipv4"]["checks"][0]["handshake_age_seconds"], 18)
        self.assertIsNone(status["ipv4"]["checks"][1]["p95_ms"])
        self.assertEqual(status["links"][0], {"rx_bps": 88.25, "tx_bps": 7.5})

    def test_partial_awg_is_not_empty(self):
        sample = self.probe(reports=dict(REPORTS, transfer=""))
        self.assertNotIn("peers", sample)
        self.assertIn("transit", sample)

    def test_stale_data(self):
        with self.assertRaises(ValueError):
            collect.transit_stats(transport(), NOW + 61, TRANSIT)
        data = transport()
        data["ipv6"]["updated"] -= 70
        status = collect.transit_stats(data, NOW, TRANSIT)
        self.assertNotIn("ipv6", status)
        self.assertIn("ipv4", status)

    def test_untrusted_fields(self):
        data = transport()
        data["ipv4"]["checks"][0].update(state="hidden", samples=float("nan"), ready="hidden")
        data["ipv6"]["active"] = "hidden"
        result = collect.transit_stats(data, NOW, TRANSIT)
        self.assertNotIn("hidden", json.dumps(result, allow_nan=False))
        self.assertNotIn("ipv6", result)
        data["order"] = {"amz31": "hidden", "wgwss": "hidden"}
        with self.assertRaises(ValueError):
            collect.transit_stats(data, NOW, TRANSIT)

    def test_invalid_peer_counters(self):
        for command, output in [("transfer", "hidden-a 0 -2"), ("latest-handshakes", "hidden-a -3")]:
            sample = self.probe(dict(REPORTS, **{command: output}))
            self.assertNotIn("peers", sample)
            self.assertIn("transit", sample)


def rule(ip="10.78.0.9"):
    return {"rule": {
        "family": "inet", "table": "awg_peer_acl", "chain": "forward", "handle": 2891,
        "expr": [
            {"match": {"op": "==", "left": {"meta": {"key": "iifname"}}, "right": "awg0"}},
            {"match": {"op": "==", "left": {"meta": {"key": "oifname"}}, "right": "awg0"}},
            {"match": {"op": "==", "left": {"payload": {"protocol": "ip", "field": "saddr"}},
                       "right": ip}},
            {"match": {"op": "==", "left": {"payload": {"protocol": "ip", "field": "daddr"}},
                       "right": {"prefix": {"addr": "192.168.192.0", "len": 24}}}},
            {"counter": {"packets": 200, "bytes": 12000}},
            {"accept": None}
        ]
    }}


class AccessTest(unittest.TestCase):
    def allowed(self, *rules):
        data = {"nftables": [{"metainfo": {}}, *rules]}
        with patch("subprocess.check_output", return_value=json.dumps(data).encode()) as command:
            result = collect.home_access(CONFIG["home_acl"])
        self.assertEqual(command.call_args.args[0],
                         ["/usr/sbin/nft", "-j", "list", "chain", "inet", "awg_peer_acl", "forward"])
        return result

    def test_allow_only_deduplicated_home_addresses(self):
        self.assertEqual(self.allowed(rule("10.78.0.11"), rule(), rule(), rule("10.78.0.0"),
                                     rule("10.78.0.255"), rule("203.0.113.1")),
                         "10.78.0.9\n10.78.0.11\n")

    def test_fail_closed_on_different_rule(self):
        for field in ("family", "table", "chain"):
            item = rule()
            item["rule"][field] = "other"
            self.assertEqual(self.allowed(item), "")
        for i in range(6):
            item = rule()
            expr = item["rule"]["expr"]
            if i <= 3:
                expr[i]["match"]["op"] = "!="
            elif i == 4:
                expr[i]["counter"]["bytes"] = -1
            else:
                expr[i] = {"drop": None}
            self.assertEqual(self.allowed(item), "")
        item = rule()
        item["rule"]["expr"][3]["match"]["right"]["prefix"]["len"] = 16
        self.assertEqual(self.allowed(item), "")
        item = rule()
        item["rule"]["expr"].insert(-2, {"match": {"op": "=="}})
        self.assertEqual(self.allowed(item), "")

    def test_revoke_after_read_failure(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "snapshot.json"
            allowed = Path(directory) / "allowed"
            with patch.object(collect, "collect", return_value={"version": 1}):
                for invalid in [b"{}", b"invalid", subprocess.TimeoutExpired("nft", 2)]:
                    allowed.write_text("10.78.0.9\n")
                    with patch("subprocess.check_output", side_effect=[invalid]):
                        collect.refresh(path, allowed, CONFIG)
                    self.assertEqual(allowed.read_text(), "")
                    self.assertEqual(json.loads(path.read_text()), {"version": 1})
                    for file in (allowed, path):
                        self.assertEqual(file.stat().st_mode & 0o777, 0o640)

    def test_failed_write_preserves_previous_snapshot(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "snapshot.json"
            collect.publish(path, "old")
            with patch("os.replace", side_effect=OSError), self.assertRaises(OSError):
                collect.publish(path, "new")
            self.assertEqual(path.read_text(), "old")
            self.assertEqual(list(path.parent.iterdir()), [path])


if __name__ == "__main__":
    unittest.main()

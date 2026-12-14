#!/usr/bin/env python3
"""Read system and VPN counters into a private, atomically replaced snapshot."""

import argparse
import ipaddress
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import time

SUBNET = ipaddress.IPv4Network("10.78.0.0/24")
STATUS = Path("/run/transit31/status.json")


def peer_ip(value):
    if not isinstance(value, str):
        raise ValueError("Expected IPv4 string")
    ip = ipaddress.IPv4Address(value)
    return ip in SUBNET and ip not in (SUBNET.network_address, SUBNET.broadcast_address)


def home_access():
    """Mirror only the bot's explicit, per-client home-LAN allow rules."""
    command = ["/usr/sbin/nft", "-j", "list", "chain", "inet", "awg_peer_acl", "forward"]
    rules = json.loads(subprocess.check_output(command, timeout=2, stderr=subprocess.DEVNULL))
    clients = set()
    for entry in rules["nftables"]:
        rule = entry.get("rule")
        if not rule or (rule.get("family"), rule.get("table"), rule.get("chain")) != (
                "inet", "awg_peer_acl", "forward"):
            continue
        expr = rule.get("expr", [])
        if not isinstance(expr, list) or len(expr) != 6:
            continue
        ip = expr[2].get("match", {}).get("right")
        counter = expr[4].get("counter")
        if not isinstance(counter, dict) or set(counter) != {"packets", "bytes"}:
            continue
        if not all(type(v) is int and v >= 0 for v in counter.values()):
            continue
        if expr == [
            {"match": {"op": "==", "left": {"meta": {"key": "iifname"}}, "right": "awg0"}},
            {"match": {"op": "==", "left": {"meta": {"key": "oifname"}}, "right": "awg0"}},
            {"match": {"op": "==", "left": {"payload": {"protocol": "ip", "field": "saddr"}},
                       "right": ip}},
            {"match": {"op": "==", "left": {"payload": {"protocol": "ip", "field": "daddr"}},
                       "right": {"prefix": {"addr": "192.168.192.0", "len": 24}}}},
            {"counter": counter},
            {"accept": None},
        ] and peer_ip(ip):
            clients.add(ip)
    return "".join(ip + "\n" for ip in sorted(clients, key=ipaddress.IPv4Address))


def host_stats():
    memory = {}
    for line in Path("/proc/meminfo").read_text().splitlines():
        key, value = line.split(":", 1)
        if key in ("MemTotal", "MemAvailable"):
            memory[key] = int(value.split()[0]) * 1024
    disk = shutil.disk_usage("/")
    return {
        "uptime": int(float(Path("/proc/uptime").read_text().split()[0])),
        "load1": os.getloadavg()[0], "cores": os.cpu_count() or 1,
        "memTotal": memory["MemTotal"],
        "memUsed": memory["MemTotal"] - memory["MemAvailable"],
        "diskTotal": disk.total, "diskUsed": disk.used,
    }


def peer_stats():
    # Join the three read-only reports here. Public keys never leave the bridge.
    # "dump" would expose private and preshared keys and must not be used.
    def report(field):
        data = subprocess.check_output(
            ["/usr/bin/awg", "show", "awg0", field], text=True, timeout=1.5,
            stderr=subprocess.DEVNULL,
        )
        return dict(line.split(None, 1) for line in data.splitlines() if line.strip())

    allowed = report("allowed-ips")
    handshakes = report("latest-handshakes")
    traffic = report("transfer")
    peers = {}
    for key, ranges in allowed.items():
        for cidr in ranges.replace(",", " ").split():
            if not cidr.endswith("/32") or ":" in cidr:
                continue
            ip = cidr[:-3]
            if not peer_ip(ip):
                continue
            # A peer may have disappeared while the commands ran. Do not invent
            # a never-connected peer or zero traffic for an incomplete sample.
            rx, tx = map(int, traffic[key].split())
            handshake = int(handshakes[key])
            if ip in peers or not all(number(v) for v in (rx, tx, handshake)):
                raise ValueError("Inconsistent peer sample")
            peers[ip] = dict(ip=ip, handshake=handshake, rx=rx, tx=tx)
    return [peers[ip] for ip in sorted(peers, key=ipaddress.IPv4Address)]


def number(value):
    return type(value) in (float, int) and 0 <= value < 2**63


def transit_stats(raw, now):
    """Allow only known fields. Never expose free-form diagnostics or endpoints."""
    def fresh(timestamp):
        return number(timestamp) and -10 <= now - timestamp <= 60

    def metrics(record, fields):
        return {k: record[k] for k in fields.split()
                if k in record and (number(record[k]) or record[k] is None)}

    def check(record):
        data = metrics(record, "dns_ms handshake_age_seconds https_check_age_seconds "
                       "jitter_ms loss_pct median_ms p95_ms proof_age_seconds rtt_ms samples ttfb_ms")
        for key in ("expected_exit", "handshake_ok", "https_ok", "loop_detected",
                    "ping_ok", "ready", "route_ok"):
            if key in record and type(record[key]) in (bool, type(None)):
                data[key] = record[key]
        if record.get("state") in ("healthy", "degraded", "down", "failed", "unknown"):
            data["state"] = record["state"]
        return data

    order = raw["order"]
    if not isinstance(order, list) or sorted(order) != ["amz31", "wgwss"] or not fresh(raw["updated"]):
        raise ValueError("Invalid or stale transport sample")
    result = {"updated": raw["updated"], "order": order}
    for family in ("ipv4", "ipv6"):
        row = raw.get(family)
        if not isinstance(row, dict) or not fresh(row.get("updated")):
            continue
        checks = row.get("checks")
        if not isinstance(checks, list) or len(checks) != 2 or not all(isinstance(c, dict) for c in checks):
            continue
        third = row.get("tailscale") if raw.get("route_order") == [*order, "wgts"] else None
        if row.get("active") not in (*order, "block") and not (
                row.get("active") == "wgts" and isinstance(third, dict)):
            continue
        # active is the installed route. rust_active is only a recommendation.
        result[family] = dict(metrics(row, "switches updated"), active=row["active"],
                              checks=[check(record) for record in checks])
        if isinstance(third, dict):
            result[family]["tailscale"] = check(third)
    links = raw.get("links")
    if isinstance(links, list) and len(links) == 2 and all(isinstance(link, dict) for link in links):
        result["links"] = [metrics(link, "rx_bps tx_bps") for link in links]
    return result


READ_ERRORS = (OSError, ValueError, KeyError, TypeError, AttributeError, subprocess.SubprocessError)


def collect():
    snapshot = {"version": 1, "hosts": {}}
    try:
        snapshot["hosts"]["bridge"] = host_stats()
    except READ_ERRORS:
        pass
    try:
        snapshot["peers"] = peer_stats()
    except READ_ERRORS:
        pass
    try:
        snapshot["transit"] = transit_stats(json.loads(STATUS.read_text()), time.time())
    except READ_ERRORS:
        pass
    snapshot["updated"] = int(time.time())
    return snapshot


def publish(path, text):
    # The existing setgid runtime directory supplies the API reader group.
    with tempfile.NamedTemporaryFile("w", dir=path.parent, delete=False) as tmp:
        try:
            tmp.write(text)
            tmp.flush()
            os.fchmod(tmp.fileno(), 0o640)
            os.replace(tmp.name, path)
        finally:
            Path(tmp.name).unlink(missing_ok=True)


def refresh(path, allow_file):
    if allow_file is not None:
        try:
            allowed = home_access()
        except READ_ERRORS:
            allowed = ""  # Never retain an old permit list after a failed nft query.
        publish(allow_file, allowed)
    publish(path, json.dumps(collect(), allow_nan=False, separators=(",", ":")))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path)
    parser.add_argument("--allow-file", type=Path, help="Write the current bot-authorized AWG addresses.")
    parser.add_argument("--interval", type=int, help="Poll every N seconds (minimum 2). Default: run once.")
    args = parser.parse_args()
    if args.interval is not None and args.interval < 2:
        parser.error("--interval must be at least 2")
    if args.allow_file is not None and args.allow_file.resolve() == args.output.resolve():
        parser.error("Choose different snapshot and allow-list paths")
    while True:
        started = time.monotonic()
        refresh(args.output, args.allow_file)
        if args.interval is None:
            return
        time.sleep(max(1, args.interval - (time.monotonic() - started)))


if __name__ == "__main__":
    main()

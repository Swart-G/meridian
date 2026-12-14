#!/usr/bin/env python3
"""Sample independent ICMP echoes and controller readiness in aligned time slots."""
from concurrent.futures import ThreadPoolExecutor
import ipaddress
import json
import os
from pathlib import Path
import re
import sqlite3
import subprocess
import time

STEP = 30
WINDOWS = {3600: 60, 86400: 48, 604800: 56}
ROOT = Path('/var/lib/meridian-history')
SNAPSHOT = Path('/run/meridian/snapshot.json')


def targets(config):
    result = {}
    for link in config:
        for family in ('ipv4', 'ipv6'):
            if family not in link:
                continue
            key = (family, link['id'])
            ip = ipaddress.ip_address(link[family])
            if (not re.fullmatch(r'[a-zA-Z0-9_-]{1,32}', key[1]) or key[1] == 'active'
                    or key in result or not re.fullmatch(r'[a-zA-Z0-9_.-]{1,15}', link['device'])
                    or ip.version != int(family[-1]) or ip.is_multicast or ip.is_unspecified):
                raise ValueError('Invalid or duplicate history target')
            result[key] = (link['device'], str(ip))
    if not 1 <= len(result) <= 16:
        raise ValueError('Expected 1..16 history targets')
    return result


def ping(pair):
    device, ip = pair
    try:
        p = subprocess.run(['/usr/bin/ping', '-n', '-I', device, '-W', '2', '-c', '1', ip],
                           stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, env={'LC_ALL': 'C'},
                           timeout=4, check=False)
    except (OSError, subprocess.TimeoutExpired):
        return None
    # A local permission, routing or tool failure is not a transmitted echo.
    if p.returncode in (0, 1):
        m = re.search(rb'^1 packets transmitted, ([01]) received,', p.stdout, re.M)
        if m:
            return m[1] == b'1'
    return None


def observations(snapshot, now, replies):
    transit = snapshot.get('transit', {})
    if not 0 <= now - snapshot.get('updated', 0) <= 20:
        transit = {}
    data = {}
    for family, channel in replies:
        row = transit.get(family, {})
        if not 0 <= now - row.get('updated', 0) <= 20:
            row = {}
        probes = dict(zip(transit.get('order', []), row.get('checks', [])))
        if 'tailscale' in row:
            probes['wgts'] = row['tailscale']
        ready = probes.get(channel, {}).get('ready')
        sample = (replies[family, channel], ready if type(ready) is bool else None)
        data[channel + '_' + family] = sample
        active = row.get('active')
        if active == channel:
            data['active_' + family] = sample
        elif active == 'block':
            data['active_' + family] = (None, False)
    return data


def open_db(path):
    db = sqlite3.connect(path)
    db.execute('PRAGMA cache_size=-2048')
    db.execute('''CREATE TABLE IF NOT EXISTS samples (
        slot INTEGER, channel TEXT, echo INTEGER, ready INTEGER,
        PRIMARY KEY(slot, channel)) WITHOUT ROWID''')
    return db


def record(db, slot, readings):
    with db:
        db.execute('DELETE FROM samples WHERE slot <= ?', (slot - max(WINDOWS)//STEP,))
        db.executemany('INSERT OR IGNORE INTO samples VALUES(?,?,?,?)',
                       [(slot, name, echo, ready) for name, (echo, ready) in readings.items()])


def report(db, slot):
    series = {}
    for seconds, bins in WINDOWS.items():
        count = seconds // STEP
        start = slot - count + 1
        rows = db.execute('''SELECT channel, (slot-?)/? AS bucket,
            count(echo), count(echo)-total(echo), count(ready), total(ready)
            FROM samples WHERE slot BETWEEN ? AND ? GROUP BY channel, bucket''',
                          (start, count // bins, start, slot))
        for name, bucket, sent, lost, checks, up in rows:
            windows = series.setdefault(name, {})
            if str(seconds) not in windows:
                windows[str(seconds)] = [[0, 0, 0, 0]] * bins
            windows[str(seconds)][bucket] = [sent, int(lost), checks, int(up)]
    return dict(updated=slot * STEP, step=STEP, series=series)


def main():
    endpoints = targets(json.loads(Path(__file__).with_suffix('.json').read_text()))
    db = open_db(ROOT/'samples.db')
    with ThreadPoolExecutor(max_workers=8) as pool:
        while True:
            now = int(time.time())
            slot = now // STEP
            try:
                snap = json.loads(SNAPSHOT.read_text())
            except (OSError, ValueError):
                snap = {}
            replies = dict(zip(endpoints, pool.map(ping, endpoints.values())))
            record(db, slot, observations(snap, now, replies))
            tmp = ROOT/'history.tmp'
            tmp.write_text(json.dumps(report(db, slot), separators=(',', ':')))
            os.replace(tmp, ROOT/'history.json')
            time.sleep(max(1, (slot + 1)*STEP - time.time()))


if __name__ == '__main__':
    main()

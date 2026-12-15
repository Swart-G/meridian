#!/usr/bin/env python3
"""Unprivileged echo and TCP sampling with independent readiness counters."""
from concurrent.futures import ThreadPoolExecutor
import ipaddress
import json
import os
from pathlib import Path
import re
import socket
import sqlite3
import subprocess
import time

ROOT = Path('/var/lib/meridian-history')
SNAPSHOT = Path('/run/meridian/snapshot.json')


def ping(c):
    cmd = ['/usr/bin/ping', '-n', '-W', '2', '-c', '1']
    if 'interface' in c:
        cmd.extend(['-I', c['interface']])
    try:
        p = subprocess.run([*cmd, c['target']], stdout=subprocess.PIPE,
                           stderr=subprocess.DEVNULL, env={'LC_ALL': 'C'}, timeout=4, check=False)
    except (OSError, subprocess.TimeoutExpired):
        return None, None
    match = re.search(rb'^1 packets transmitted, ([01]) received,', p.stdout, re.M)
    if p.returncode not in (0, 1) or not match:
        return None, None
    rtt = re.search(rb'^rtt .*? = [\d.]+/([\d.]+)/', p.stdout, re.M)
    return match[1] == b'1', float(rtt[1]) if rtt else None


def tcp(c):
    family = socket.AF_INET6 if ':' in c['target'] else socket.AF_INET
    with socket.socket(family, socket.SOCK_STREAM) as conn:
        conn.settimeout(2)
        if 'interface' in c:
            conn.setsockopt(socket.SOL_SOCKET, socket.SO_BINDTODEVICE, c['interface'].encode() + b'\0')
        start = time.monotonic()
        try:
            conn.connect((c['target'], c['port']))
        except PermissionError:
            raise
        except OSError:
            return False, None
        return True, round((time.monotonic() - start) * 1000, 3)


def probe(c):
    try:
        return ping(c) if c['type'] == 'ping' else tcp(c)
    except (OSError, ValueError):
        return None, None


def observations(snapshot, now, config, results):
    transit = snapshot.get('transit', {})
    if not 0 <= now - snapshot.get('updated', 0) <= 20:
        transit = {}
    reserve = next((c.get('reserve') for c in config['collectors'] if c['type'] == 'transit'), None)
    data = {}
    for c in config['collectors']:
        key = c['id']
        if key not in results:
            continue
        ok, _ = results[key]
        if 'channel' not in c:
            data[key] = (ok if c['type'] == 'ping' else None, ok)
            continue
        channel = c['channel']
        family = 'ipv' + str(ipaddress.ip_address(c['target']).version)
        row = transit.get(family, {})
        if not 0 <= now - row.get('updated', 0) <= 20:
            row = {}
        probes = dict(zip(transit.get('order', []), row.get('checks', [])))
        if reserve and 'tailscale' in row:
            probes[reserve] = row['tailscale']
        ready = probes.get(channel, {}).get('ready')
        data[key] = (ok, ready if type(ready) is bool else None)
        active = row.get('active')
        if active == channel:
            data['active_' + family] = data[key]
        elif active == 'block':
            data['active_' + family] = (None, False)
    return data


def open_db(path):
    db = sqlite3.connect(path)
    db.execute('PRAGMA cache_size=-2048')
    db.execute('''CREATE TABLE IF NOT EXISTS samples (
        slot INTEGER, channel TEXT, echo INTEGER, ready INTEGER,
        PRIMARY KEY(slot, channel)) WITHOUT ROWID''')
    # Import the v2 database only once. Cumulative counters avoid re-reading
    # months of observations for each timeline on every polling cycle.
    if not db.execute("SELECT 1 FROM sqlite_master WHERE name='totals'").fetchone():
        with db:
            db.execute('BEGIN')
            db.execute('''CREATE TABLE totals (
                channel TEXT, slot INTEGER, sent INTEGER, lost INTEGER, checks INTEGER, up INTEGER,
                PRIMARY KEY(channel, slot)) WITHOUT ROWID''')
            db.execute('''INSERT INTO totals SELECT channel,slot,
                count(echo) OVER w, count(echo) OVER w - total(echo) OVER w,
                count(ready) OVER w, total(ready) OVER w FROM samples
                WINDOW w AS (PARTITION BY channel ORDER BY slot)''')
    return db


def counters(db, name, slot):
    return db.execute('''SELECT sent,lost,checks,up FROM totals
        WHERE channel=? AND slot<=? ORDER BY slot DESC LIMIT 1''', (name, slot)).fetchone() or (0, 0, 0, 0)


def record(db, slot, readings, step=30, days=7):
    cutoff = slot - days * 86400 // step
    with db:
        last = db.execute('SELECT max(slot) FROM samples').fetchone()[0]
        if last is not None and slot <= last:
            return
        expired = [row[0] for row in db.execute(
            'SELECT DISTINCT channel FROM samples WHERE slot<=?', (cutoff,))]
        db.execute('DELETE FROM samples WHERE slot<=?', (cutoff,))
        for name in expired:
            # Keep one baseline before the oldest possible bin, even across a gap.
            db.execute('''DELETE FROM totals WHERE channel=? AND slot<(
                SELECT max(slot) FROM totals WHERE channel=? AND slot<=?)''', (name, name, cutoff))
        for name, (echo, ready) in readings.items():
            db.execute('INSERT INTO samples VALUES(?,?,?,?)', (slot, name, echo, ready))
            previous = counters(db, name, slot)
            delta = (echo is not None, echo is False, ready is not None, ready is True)
            db.execute('INSERT INTO totals VALUES(?,?,?,?,?,?)',
                       (name, slot, *(a+b for a, b in zip(previous, delta))))


def windows(step, days):
    limits = {3600: 60, 86400: 48, 604800: 56, 2592000: 60, 7776000: 90}
    if days * 86400 not in limits:
        limits[days * 86400] = 60
    return {duration: max(i for i in range(1, count+1) if duration % (step*i) == 0)
            for duration, count in limits.items() if duration <= days * 86400}


def report(db, slot, names, step=30, days=7):
    series = {}
    for name in names:
        series[name] = {}
        for seconds, bins in windows(step, days).items():
            count = seconds // step
            start = slot - count
            prev = counters(db, name, start)
            rows = []
            for i in range(1, bins+1):
                current = counters(db, name, start + i * (count // bins))
                rows.append([b-a for a, b in zip(prev, current)])
                prev = current
            series[name][str(seconds)] = rows
    return dict(updated=slot * step, step=step, series=series)


def sample(config, db, pool, endpoints, now):
    step, days = config['history']['interval'], config['history']['retention_days']
    try:
        snap = json.loads(SNAPSHOT.read_text())
    except (OSError, ValueError):
        snap = {}
    results = dict(zip(endpoints, pool.map(probe, endpoints.values())))
    data = observations(snap, now, config, results)
    names = list(endpoints)
    for c in endpoints.values():
        if 'channel' in c:
            name = 'active_ipv' + str(ipaddress.ip_address(c['target']).version)
            if name not in names:
                names.append(name)
    slot = now // step
    record(db, slot, data, step, days)
    history = report(db, slot, names, step, days)
    history['probes'] = {key: dict(ok=ok, ms=ms, updated=now) for key, (ok, ms) in results.items()}
    return history


def main(config):
    endpoints = {c['id']: c for c in config['collectors'] if c['type'] in ('ping', 'tcp')}
    step = config['history']['interval']
    db = open_db(ROOT/('samples.db' if step == 30 else f'samples-{step}.db'))
    with ThreadPoolExecutor(max_workers=8) as pool:
        while True:
            now = int(time.time())
            history = sample(config, db, pool, endpoints, now)
            tmp = ROOT/'history.tmp'
            tmp.write_text(json.dumps(history, separators=(',', ':')))
            os.replace(tmp, ROOT/'history.json')
            time.sleep(max(1, (now // step + 1)*step - time.time()))

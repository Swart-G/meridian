"""Root-owned deployment settings. Only the projected topology is served to clients."""
import hashlib
import ipaddress
import json
from pathlib import Path
import re

DEFAULT = Path('/etc/meridian-agent/agent.json')
IDENT = r'[a-zA-Z0-9_-]{1,48}'
DEVICE = r'[a-zA-Z0-9_][a-zA-Z0-9_.-]{0,14}'


def check(ok, message):
    if not ok:
        raise ValueError(message)


def label(value):
    check(isinstance(value, str) and value.strip() and len(value) <= 128 and
          all(ord(c) >= 32 for c in value), 'invalid title')
    return value


def name(value, pattern=IDENT):
    check(isinstance(value, str) and re.fullmatch(pattern, value), 'invalid identifier')
    return value


def fields(obj, allowed):
    check(isinstance(obj, dict) and set(obj) <= set(allowed.split()), 'unexpected configuration field')


def integer(n, low, high):
    check(type(n) is int and low <= n <= high, f'expected integer {low}..{high}')
    return n


def address(value):
    check(isinstance(value, str) and '%' not in value, 'expected a literal IP')
    ip = ipaddress.ip_address(value)
    check(not (ip.is_multicast or ip.is_unspecified or getattr(ip, 'ipv4_mapped', None)), 'invalid IP')
    return str(ip)


def read(path):
    check(path.stat().st_size <= 256 * 1024, 'configuration too large')
    def unique(kv):
        result = dict(kv)
        check(len(result) == len(kv), 'duplicate JSON key')
        return result
    return json.loads(path.read_text(encoding='utf-8'), object_pairs_hook=unique)


def load(path=DEFAULT):
    config = read(path)
    fields(config, 'server collectors history home_acl topology client')
    server = config['server']
    fields(server, 'name port tls_name listeners')
    label(server['name'])
    integer(server.setdefault('port', 8844), 1024, 65535)
    name(server.setdefault('tls_name', 'meridian.internal'), r'[a-zA-Z0-9][a-zA-Z0-9.-]{0,126}')
    listeners = server.setdefault('listeners', [
        dict(interface='lo', address='127.0.0.1', mode='local', allow=['127.0.0.1/32'])])
    check(isinstance(listeners, list) and 1 <= len(listeners) <= 16, 'invalid listeners')
    acl = config.get('home_acl')
    if acl is not None:
        fields(acl, 'interface table chain subnet home')
        name(acl['interface'], DEVICE)
        for key in ('table', 'chain'):
            name(acl[key], r'[a-zA-Z0-9_]{1,48}')
        for key in ('subnet', 'home'):
            ipaddress.IPv4Network(acl[key])
    bindings = set()
    modes = {}
    for entry in listeners:
        fields(entry, 'address interface allow mode title home_acl')
        key = name(entry['mode'])
        name(entry['interface'], DEVICE)
        title = label(entry.get('title', key))
        check(modes.setdefault(key, title) == title, 'inconsistent mode title')
        ip = entry['address'] = address(entry['address'])
        check(ip not in bindings, 'duplicate binding')
        bindings.add(ip)
        check(isinstance(entry['allow'], list) and 1 <= len(entry['allow']) <= 128, 'missing allow-list')
        nets = [ipaddress.ip_network(v) for v in entry['allow']]
        check(all(n.prefixlen and n.version == ipaddress.ip_address(ip).version for n in nets),
              'require explicit matching networks')
        entry['allow'] = [str(n) for n in nets]
        check(type(entry.get('home_acl', False)) is bool, 'invalid ACL flag')
        if entry.get('home_acl'):
            check(acl and entry['interface'] == acl['interface'] and all(
                n.version == 4 and n.subnet_of(ipaddress.ip_network(acl['subnet'])) for n in nets),
                'home access policy does not match listener')
        if acl and entry['interface'] == acl['interface']:
            check(entry.get('home_acl'), 'missing home ACL on protected interface')
    check(len(modes) <= 8 and all(sum(e['mode'] == k for e in listeners) <= 4 for k in modes), 'mode limits')
    client = config.setdefault('client', {})
    fields(client, 'defaultMode adapter probes')
    check(client.get('defaultMode', next(iter(modes))) in modes, 'invalid default mode')
    check(client.get('adapter', 'json') in ('meridian', 'json'), 'invalid adapter')
    for key, routes in client.get('probes', {}).items():
        name(key)
        check(routes and set(routes) <= modes.keys(), 'unknown phone mode')
        for dest in routes.values():
            fields(dest, 'host port')
            address(dest['host'])
            integer(dest['port'], 1, 65535)

    history = config.setdefault('history', {})
    fields(history, 'interval retention_days')
    step = integer(history.setdefault('interval', 30), 10, 300)
    check(3600 % step == 0, 'interval must divide 3600')
    integer(history.setdefault('retention_days', 90), 1, 365)
    sources = config['collectors']
    check(isinstance(sources, list) and 1 <= len(sources) <= 32, 'expected 1..32 collectors')
    ids = {'agent', 'active_ipv4', 'active_ipv6'}
    controller = None
    legacy = False
    for c in sources:
        kind = c['type']
        extra = {'system': '', 'awg': 'interface subnet legacy', 'wireguard': 'interface subnet legacy',
                 'tcp': 'target port interface', 'ping': 'target interface channel',
                 'transit': 'status channels reserve'}
        check(kind in extra, 'unknown collector')
        fields(c, 'type id title ' + extra[kind])
        if 'interface' in c:
            name(c['interface'], DEVICE)
        default_id = kind
        if kind in ('awg', 'wireguard'):
            default_id = c['interface']
            if 'subnet' in c:
                ipaddress.ip_network(c['subnet'])
            check(type(c.get('legacy', False)) is bool, 'invalid legacy flag')
            if c.get('legacy'):
                check(not legacy, 'only one legacy peer list')
                legacy = True
        if kind == 'transit':
            check(controller is None, 'duplicate controller')
            controller = c
            check(c['status'].startswith('/run/') and '..' not in Path(c['status']).parts, 'invalid status path')
            keys = [name(k) for k in c['channels']]
            check(1 <= len(keys) <= 16 and len(set(keys)) == len(keys), 'invalid channel list')
            if 'reserve' in c:
                check(name(c['reserve']) not in keys, 'duplicate reserve')
        if kind in ('tcp', 'ping'):
            c['target'] = address(c['target'])
            if kind == 'tcp':
                integer(c['port'], 1, 65535)
            default_id += '_' + c['target'].replace('.', '_').replace(':', '_')
            if kind == 'tcp':
                default_id += '_' + str(c['port'])
        key = name(c.setdefault('id', default_id.replace('.', '_')))
        check(key not in ids, 'duplicate or reserved collector id')
        ids.add(key)
        label(c.get('title', key))
    probes = [c for c in sources if c['type'] in ('ping', 'tcp')]
    check(len(probes) <= 16, 'at most 16 probe targets')
    routes = set()
    for c in probes:
        if 'channel' in c:
            route = (c['channel'], ipaddress.ip_address(c['target']).version)
            check(controller and name(c['channel']) in [*controller['channels'], controller.get('reserve')]
                  and route not in routes, 'unknown or duplicate route')
            routes.add(route)
    layout = config.get('topology', 'auto')
    check(layout in ('auto', 'custom', 'custom+auto'), 'invalid topology')
    view = read(path.with_name('topology.json')) if layout != 'auto' else dict(graphs=[])
    fields(view, 'graphs title data')
    view.setdefault('title', server['name'])
    label(view['title'])
    if layout != 'custom':
        view['graphs'].append(automatic(config))
    validate_view(view, client)
    body = json.dumps(view, ensure_ascii=False, allow_nan=False, separators=(',', ':')).encode()
    check(len(body) <= 192 * 1024, 'topology too large')
    config['view'] = dict(view, version=1, revision=hashlib.sha256(body).hexdigest())
    return config


def validate_view(view, client):
    graphs = view['graphs']
    check(isinstance(graphs, list) and 1 <= len(graphs) <= 16, 'invalid graph count')
    seen = set()
    for g in graphs:
        check(name(g['id']) not in seen, 'duplicate graph')
        seen.add(g['id'])
        label(g['title'])
        nodes = g['nodes']
        edges = g.get('edges', [])
        check(1 <= len(nodes) <= 96 and len(edges) <= 192, 'invalid graph size')
        ids = {name(item['id']) for item in nodes + edges}
        check(len(ids) == len(nodes)+len(edges), 'duplicate graph item')
        for item in nodes + edges:
            label(item['title'])
            if 'probe' in item:
                check(item['probe'] in client.get('probes', {}), 'unknown phone probe')
        points = {(integer(n.get('x', i % 2), 0, 15), integer(n.get('y', i // 2), 0, 63))
                  for i, n in enumerate(nodes)}
        check(len(points) == len(nodes), 'duplicate node location')
        names = {node['id'] for node in nodes}
        for e in edges:
            check(e['from'] in names and e['to'] in names, 'unknown endpoint')


def automatic(config):
    def metric(title, field, fmt='value'):
        return dict(title=title, path=field, format=fmt)
    root = dict(id='agent', title=config['server']['name'], icon='server',
                status='api._online', metrics=[])
    nodes, edges, sla = [root], [], []
    for c in config['collectors']:
        key, kind = c['id'], c['type']
        title = c.get('title', key)
        if kind == 'system':
            p = 'api.hosts.' + key + '.'
            root['metrics'].extend([metric('Время работы', p+'uptime', 'duration'),
                                    metric('Нагрузка за минуту', p+'load1'),
                                    metric('ОЗУ занято', p+'memUsed', 'bytes'),
                                    metric('ОЗУ всего', p+'memTotal', 'bytes'),
                                    metric('Диск занят', p+'diskUsed', 'bytes'),
                                    metric('Диск всего', p+'diskTotal', 'bytes')])
            continue
        elif kind in ('awg', 'wireguard'):
            nodes.append(dict(id=key, title=title, icon='group', description=c['interface'],
                              members=dict(path='api.vpn.'+key+'.peers', name='ip', status='active',
                                           metrics=[metric('Принято', 'rx', 'bytes'), metric('Передано', 'tx', 'bytes'),
                                                    metric('Рукопожатие', 'handshake', 'time')])))
        elif kind in ('tcp', 'ping'):
            p = 'api.probes.' + key + '.'
            latency = dict(title='Задержка', path=p+'ms', unit='мс')
            nodes.append(dict(id=key, title=title, icon='globe', status=p+'ok', caption=latency,
                              description=c['target'] + (' · '+str(c['port']) if 'port' in c else ''),
                              metrics=[latency, metric('Проверено', p+'updated', 'time')]))
            sla.append(dict(title=title, path='api.history', key=key,
                            description=('TCP · доступность порта. ICMP не измеряется.' if kind == 'tcp'
                                         else 'ICMP · ответ на контрольный пакет.' if 'channel' not in c
                                         else 'Готовность по данным контроллера и потери ICMP.')))
        else:
            continue
        edge = {'id': 'link_' + str(len(edges)), 'title': kind.upper(), 'from': 'agent', 'to': key}
        if 'status' in nodes[-1]:
            edge['status'] = nodes[-1]['status']
        edges.append(edge)
    return dict(id='auto', title='Измерения сервера', nodes=nodes, edges=edges, sla=sla)


def restrictions(config):
    """Generate exact outbound/inbound systemd address sets from validated addresses."""
    addresses = {'api': [net for e in config['server']['listeners'] for net in e['allow']],
                 'history': [c['target'] for c in config['collectors'] if 'target' in c]}
    return {key: '[Service]\nIPAddressAllow=\nIPAddressAllow=' + ' '.join(sorted(set(values))) + '\n'
            for key, values in addresses.items()}

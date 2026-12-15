"""Run via python3 -IB /usr/local/lib/meridian <command>."""
import argparse
import asyncio
from pathlib import Path
import agent

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('command', choices=['check', 'collect', 'history', 'api', 'profile', 'policy', 'tls-name'])
parser.add_argument('--config', type=Path, default=agent.DEFAULT)
parser.add_argument('--offline', action='store_true', help='Export a standalone v2 profile')
args = parser.parse_args()
try:
    config = agent.load(args.config)
except (ValueError, KeyError, TypeError, AttributeError, OSError) as exc:
    raise SystemExit(f'Invalid Meridian configuration: {exc}') from exc
if args.command == 'check':
    print('OK:', len(config['collectors']), 'collectors,', len(config['view']['graphs']),
          'graphs, revision', config['view']['revision'][:12])
elif args.command == 'profile':
    import profile
    profile.main(config, args.offline)
elif args.command == 'tls-name':
    print(config['server']['tls_name'])
elif args.command == 'policy':
    for unit, text in agent.restrictions(config).items():
        directory = Path(f'/etc/systemd/system/meridian-{unit}.service.d')
        directory.mkdir(mode=0o755, exist_ok=True)
        tmp = directory/'30-agent.tmp'
        tmp.write_text(text)
        tmp.chmod(0o644)
        tmp.replace(directory/'30-agent.conf')
elif args.command == 'api':
    import serve
    asyncio.run(serve.main(config))
elif args.command == 'collect':
    import collect
    collect.main(config)
elif args.command == 'history':
    import history
    history.main(config)

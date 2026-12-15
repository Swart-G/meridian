#!/bin/sh
# Fresh installs default to loopback. Existing settings change only with an explicit input path.
set -eu
input=${1:-}
if [ -n "$input" ]; then input=$(realpath "$input"); fi
cd "$(dirname "$0")"
umask 077
dir=/usr/local/lib/meridian
cfg=/etc/meridian
settings=/etc/meridian-agent
prior=/etc/systemd/system/meridian-api.service.d/20-tail.conf
if [ -z "$input" ] && [ ! -f "$settings/agent.json" ]; then
    if [ -e "$dir/serve.py" ]; then
        echo 'Upgrading from v2 requires an explicit agent.json to preserve the listeners.' >&2
        exit 1
    fi
    input=$PWD/agent.json
fi
source=${input:-$settings/agent.json}
python3 -IB . check --config "$source"
host=$(python3 -IB . tls-name --config "$source")
if [ -e "$cfg/cert.pem" ]; then
    openssl x509 -in "$cfg/cert.pem" -noout -checkhost "$host" | grep -q 'does match certificate'
fi
if [ -e "$prior" ]; then
    echo "86569979e4f61f889629415d42dc5abe0ec1bcc5c0d143d76174d27344368a0e  $prior" | sha256sum --check -
fi
if ! getent passwd meridian >/dev/null; then
    useradd --system --user-group --no-create-home --home-dir /nonexistent --shell /usr/sbin/nologin meridian
fi
test "$(id -gn meridian)" = meridian
test "$(getent passwd meridian | cut -d: -f7)" = /usr/sbin/nologin
install -d -m755 "$dir"
install -d -m750 -g meridian "$cfg" "$settings"
if [ ! -e "$cfg/key.pem" ] && [ ! -e "$cfg/cert.pem" ]; then
    openssl req -x509 -newkey ec -pkeyopt ec_paramgen_curve:prime256v1 -nodes \
        -days 1825 -subj "/CN=$host" -addext "subjectAltName=DNS:$host" \
        -addext 'basicConstraints=critical,CA:FALSE' -addext 'extendedKeyUsage=serverAuth' \
        -keyout "$cfg/key.pem" -out "$cfg/cert.pem"
fi
if [ ! -e "$cfg/token" ]; then openssl rand -hex 32 > "$cfg/token"; fi
chown root:meridian "$cfg/key.pem" "$cfg/cert.pem" "$cfg/token"
chmod 640 "$cfg/key.pem" "$cfg/cert.pem" "$cfg/token"
if [ -n "$input" ] && [ "$input" != "$settings/agent.json" ]; then
    install -m640 -g meridian "$input" "$settings/agent.json"
    if [ -f "$(dirname "$input")/topology.json" ]; then
        install -m640 -g meridian "$(dirname "$input")/topology.json" "$settings/topology.json"
    fi
fi
install -m644 __main__.py agent.py collect.py serve.py profile.py history.py "$dir/"
install -m755 apply.sh "$dir/"
systemd-analyze verify ./meridian-collect.service ./meridian-api.service ./meridian-history.service
install -m644 meridian-collect.service meridian-api.service meridian-history.service /etc/systemd/system/
if [ -f "$prior" ]; then mv "$prior" "$prior.v2"; fi
systemctl enable meridian-collect.service meridian-api.service meridian-history.service
"$dir/apply.sh"

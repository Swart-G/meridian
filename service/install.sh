#!/bin/sh
# Run as root on the entrance VPS, from the directory containing these files.
set -eu
cd "$(dirname "$0")"
umask 077
dir=/usr/local/lib/meridian
cfg=/etc/meridian
if ! getent passwd meridian >/dev/null; then
    useradd --system --user-group --no-create-home --home-dir /nonexistent --shell /usr/sbin/nologin meridian
fi
test "$(id -gn meridian)" = meridian
test "$(getent passwd meridian | cut -d: -f7)" = /usr/sbin/nologin
install -d -m 755 "$dir"
install -d -m 750 -g meridian "$cfg"
install -m 644 collect.py serve.py profile.py history.py history.json "$dir/"
if [ ! -e "$cfg/key.pem" ] && [ ! -e "$cfg/cert.pem" ]; then
    openssl req -x509 -newkey ec -pkeyopt ec_paramgen_curve:prime256v1 -nodes \
        -days 1825 -subj '/CN=meridian.internal' -addext 'subjectAltName=DNS:meridian.internal' \
        -addext 'basicConstraints=critical,CA:FALSE' -addext 'extendedKeyUsage=serverAuth' \
        -keyout "$cfg/key.pem" -out "$cfg/cert.pem"
fi
if [ ! -e "$cfg/token" ]; then openssl rand -hex 32 > "$cfg/token"; fi
chown root:meridian "$cfg/key.pem" "$cfg/cert.pem" "$cfg/token"
chmod 640 "$cfg/key.pem" "$cfg/cert.pem" "$cfg/token"
systemd-analyze verify ./meridian-collect.service ./meridian-api.service ./meridian-history.service
install -m 644 meridian-collect.service meridian-api.service meridian-history.service /etc/systemd/system/
if [ "${MERIDIAN_ENABLE_TAILSCALE:-0}" = 1 ]; then
    install -d -m755 /etc/systemd/system/meridian-api.service.d
    install -m644 20-tail.conf /etc/systemd/system/meridian-api.service.d/20-tail.conf
fi
systemctl daemon-reload
systemctl enable meridian-collect.service meridian-api.service meridian-history.service
systemctl restart meridian-collect.service meridian-api.service meridian-history.service

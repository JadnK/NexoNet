#!/usr/bin/env bash
# NexoNet installer for Linux (systemd).
# Usage: curl -fsSL https://raw.githubusercontent.com/JadnK/NexoNet/main/packaging/install.sh | sudo bash
#        sudo bash install.sh [--version 1.0.0] [--jar ./NexoNet.jar] [--port 8080] [--dir /opt/nexonet] [--no-runas]
set -euo pipefail

REPO="JadnK/NexoNet"
DIR="/opt/nexonet"
PORT=8080
VERSION="latest"
LOCAL_JAR=""
RUNAS=1
WORKER=0
HEAD=""
NODE=""
SECRET=""
INTERNAL_HOST=""
INSECURE_CLUSTER=0

while [ $# -gt 0 ]; do
  case "$1" in
    --version) VERSION="$2"; shift 2 ;;
    --jar) LOCAL_JAR="$(realpath "$2")"; shift 2 ;;
    --port) PORT="$2"; shift 2 ;;
    --dir) DIR="$2"; shift 2 ;;
    --no-runas) RUNAS=0; shift ;;
    --worker) WORKER=1; shift ;;
    --head) HEAD="$2"; shift 2 ;;
    --name) NODE="$2"; shift 2 ;;
    --internal-host) INTERNAL_HOST="$2"; shift 2 ;;
    --allow-insecure-cluster) INSECURE_CLUSTER=1; shift ;;
    -h|--help) sed -n '2,4p' "$0"; exit 0 ;;
    *) echo "Unbekannte Option: $1" >&2; exit 1 ;;
  esac
done

say()  { printf '\033[1;33m==>\033[0m %s\n' "$*"; }
fail() { printf '\033[1;31mFehler:\033[0m %s\n' "$*" >&2; exit 1; }

[ "$(id -u)" -eq 0 ] || fail "Bitte mit sudo ausführen."
command -v systemctl >/dev/null || fail "systemd wird benötigt."

if [ "$WORKER" -eq 1 ]; then
  if [ -z "$HEAD" ] || [ -z "$INTERNAL_HOST" ] || ! [[ "$NODE" =~ ^[A-Za-z0-9_-]{2,32}$ ]]; then
    fail "Worker benötigt --head, --name und --internal-host."
  fi
  if [[ "$HEAD" =~ ^[Ww][Ss]:// ]] && [ "$INSECURE_CLUSTER" -ne 1 ]; then
    fail "WS ist unsicher. WSS verwenden oder im geschützten VPN --allow-insecure-cluster ausdrücklich angeben."
  fi
  if [ -e "$DIR/config.json" ] || [ -e "$DIR/NexoNet.jar" ] \
    || [ -e /etc/systemd/system/nexonet.service ] \
    || systemctl cat nexonet.service >/dev/null 2>&1; then
    fail "Eine NexoNet-Installation existiert bereits; nichts wurde überschrieben."
  fi
  read -r SECRET || fail "Worker-Secret fehlt auf stdin."
  [ -n "$SECRET" ] || fail "Worker-Secret ist leer."
  command -v python3 >/dev/null || fail "Python 3 wird benötigt."
fi

java_major() {
  java -version 2>&1 | awk -F'"' '/version/ {split($2, v, "."); print (v[1] == "1" ? v[2] : v[1]); exit}'
}

if ! command -v java >/dev/null || [ "$(java_major)" -lt 21 ]; then
  say "Installiere Java 21"
  if command -v apt-get >/dev/null; then
    apt-get update -qq && apt-get install -y -qq openjdk-21-jre-headless sudo curl
  elif command -v dnf >/dev/null; then
    dnf install -y -q java-21-openjdk-headless sudo curl
  elif command -v pacman >/dev/null; then
    pacman -Sy --noconfirm --needed jre21-openjdk-headless sudo curl
  else
    fail "Java 21 nicht gefunden. Bitte selbst installieren (z. B. https://adoptium.net) und erneut starten."
  fi
fi
command -v sudo >/dev/null || fail "sudo wird benötigt."
JAVA="$(readlink -f "$(command -v java)")"
say "Java: $JAVA (Version $(java_major))"

say "Lege Benutzer an"
getent group nexonet >/dev/null || groupadd --system nexonet
id nexonet >/dev/null 2>&1 || useradd --system --gid nexonet --home-dir "$DIR" --shell /usr/sbin/nologin nexonet
# the managed network database runs in Docker: NexoNet needs to talk to it
if getent group docker >/dev/null 2>&1; then
  usermod -aG docker nexonet
else
  echo "Hinweis: Docker ist nicht installiert. Für die verwaltete Netzwerk-Datenbank Docker installieren und dann:"
  echo "  usermod -aG docker nexonet && systemctl restart nexonet"
fi
if [ "$RUNAS" -eq 1 ]; then
  id nexonet-mc >/dev/null 2>&1 || useradd --system --gid nexonet --no-create-home --shell /usr/sbin/nologin nexonet-mc
fi

mkdir -p "$DIR"
if [ -n "$LOCAL_JAR" ]; then
  say "Kopiere $LOCAL_JAR"
  install -m 640 "$LOCAL_JAR" "$DIR/NexoNet.jar.new"
else
  if [ "$VERSION" = "latest" ]; then
    URL="https://github.com/$REPO/releases/latest/download/NexoNet.jar"
  else
    URL="https://github.com/$REPO/releases/download/v${VERSION#v}/NexoNet.jar"
  fi
  say "Lade $URL"
  curl -fL --progress-bar -o "$DIR/NexoNet.jar.new" "$URL"
fi
UPDATE=0
if systemctl is-active --quiet nexonet; then
  UPDATE=1
  say "Stoppe NexoNet für das Update"
  systemctl stop nexonet
fi
mv -f "$DIR/NexoNet.jar.new" "$DIR/NexoNet.jar"

if [ ! -f "$DIR/config.json" ]; then
  RUNAS_USER=""
  [ "$RUNAS" -eq 1 ] && RUNAS_USER="nexonet-mc"
  if [ "$WORKER" -eq 1 ]; then
    printf '%s\n' "$SECRET" | python3 -c '
import json, os, sys
path, head, name, runas, internal_host, insecure = sys.argv[1:]
secret = sys.stdin.readline().rstrip("\n")
config = {"role": "WORKER", "nodeName": name, "cluster": {"headAddress": head, "secret": secret,
          "allowInsecureTransport": insecure == "1"},
          "services": {"runAsUser": runas}, "network": {"internalHost": internal_host}}
fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
with os.fdopen(fd, "w") as f:
    json.dump(config, f, indent=2)
' "$DIR/config.json" "$HEAD" "$NODE" "$RUNAS_USER" "$INTERNAL_HOST" "$INSECURE_CLUSTER"
    unset SECRET
  else
  cat > "$DIR/config.json" <<EOF
{
  "web": { "port": $PORT },
  "services": { "runAsUser": "$RUNAS_USER" }
}
EOF
  fi
fi
# Everything belongs to nexonet – except the data of the database container: it belongs to the database's own
# user inside the container, and taking it away breaks MariaDB/PostgreSQL ("Permission denied").
find "$DIR" -path "$DIR/database/*" -prune -o -exec chown -h nexonet:nexonet {} +
chmod 750 "$DIR"

if [ "$RUNAS" -eq 1 ]; then
  say "Richte sudo für nexonet-mc ein"
  TMP="$(mktemp)"
  cat > "$TMP" <<'EOF'
# NexoNet starts Minecraft servers as nexonet-mc – and may do nothing else with sudo.
Defaults:nexonet umask=0007, umask_override
Defaults:nexonet env_keep += "NEXONET_SERVICE NEXONET_TASK NEXONET_TOKEN NEXONET_BRIDGE_URL NEXONET_GUARD_TOKEN NEXONET_NODE"
Defaults:nexonet !requiretty
nexonet ALL=(nexonet-mc) NOPASSWD: ALL
EOF
  visudo -cf "$TMP" >/dev/null || fail "sudoers-Datei ungültig"
  install -m 440 "$TMP" /etc/sudoers.d/nexonet
  rm -f "$TMP"
fi

say "Installiere systemd-Dienst"
cat > /etc/systemd/system/nexonet.service <<EOF
[Unit]
Description=NexoNet – Minecraft-Netzwerk
Documentation=https://github.com/$REPO
After=network-online.target
Wants=network-online.target

[Service]
User=nexonet
Group=nexonet
WorkingDirectory=$DIR
UMask=0027
ExecStart=$JAVA -Xms256m -Xmx768m -jar $DIR/NexoNet.jar --data $DIR
SuccessExitStatus=143
KillMode=mixed
TimeoutStopSec=180
Restart=on-failure
RestartSec=5
LimitNOFILE=65536

[Install]
WantedBy=multi-user.target
EOF
systemctl daemon-reload
systemctl enable --now nexonet

if [ "$WORKER" -eq 1 ]; then
  sleep 2
  systemctl is-active --quiet nexonet || fail "Worker-Dienst nicht aktiv. Details: journalctl -u nexonet -n 100 --no-pager"
  say "Worker-Dienst gestartet. Verbindung prüfen: journalctl -u nexonet -f"
  exit 0
fi

if [ "$UPDATE" -eq 1 ]; then
  say "Update abgeschlossen. NexoNet läuft wieder."
  exit 0
fi

say "Warte auf den Start"
for _ in $(seq 1 30); do
  [ -f "$DIR/setup-token.txt" ] && break
  sleep 1
done

IP="$(hostname -I 2>/dev/null | awk '{print $1}')"
echo
if [ -f "$DIR/setup-token.txt" ]; then
  echo "  NexoNet läuft."
  echo
  echo "  Panel:      http://${IP:-<server-ip>}:$PORT"
  echo "  Setup-Code: $(cat "$DIR/setup-token.txt")"
  echo
  echo "  Öffne das Panel, gib den Code ein und lege dein Admin-Konto an."
else
  echo "  NexoNet läuft. Panel: http://${IP:-<server-ip>}:$PORT"
  echo "  Log ansehen: journalctl -u nexonet -f"
fi
echo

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

while [ $# -gt 0 ]; do
  case "$1" in
    --version) VERSION="$2"; shift 2 ;;
    --jar) LOCAL_JAR="$(realpath "$2")"; shift 2 ;;
    --port) PORT="$2"; shift 2 ;;
    --dir) DIR="$2"; shift 2 ;;
    --no-runas) RUNAS=0; shift ;;
    -h|--help) sed -n '2,4p' "$0"; exit 0 ;;
    *) echo "Unbekannte Option: $1" >&2; exit 1 ;;
  esac
done

say()  { printf '\033[1;33m==>\033[0m %s\n' "$*"; }
fail() { printf '\033[1;31mFehler:\033[0m %s\n' "$*" >&2; exit 1; }

[ "$(id -u)" -eq 0 ] || fail "Bitte mit sudo ausführen."
command -v systemctl >/dev/null || fail "systemd wird benötigt."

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
  cat > "$DIR/config.json" <<EOF
{
  "web": { "port": $PORT },
  "services": { "runAsUser": "$RUNAS_USER" }
}
EOF
fi
chown -R nexonet:nexonet "$DIR"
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
systemctl enable --now nexonet >/dev/null 2>&1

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

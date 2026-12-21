#!/usr/bin/env bash
# Usage: bash worker-install.sh --test|--install --head ws://host:2560 --name node-2 --version <head-version>
set -euo pipefail

MODE=""
HEAD=""
NODE=""
VERSION=""
INSECURE=0
while [ "$#" -gt 0 ]; do
  case "$1" in
    --test|--install) [ -z "$MODE" ] || { echo "Nur einen Modus angeben." >&2; exit 2; }; MODE="$1"; shift ;;
    --head) HEAD="$2"; shift 2 ;;
    --name) NODE="$2"; shift 2 ;;
    --version) VERSION="${2#v}"; shift 2 ;;
    --allow-insecure-cluster) INSECURE=1; shift ;;
    *) echo "Unbekannte Option: $1" >&2; exit 2 ;;
  esac
done
if [ -z "$MODE" ] || [ -z "$HEAD" ] || ! [[ "$NODE" =~ ^[A-Za-z0-9_-]{2,32}$ ]] \
  || ! [[ "$VERSION" =~ ^[0-9]+\.[0-9]+\.[0-9]+([.-][A-Za-z0-9.-]+)?$ ]]; then
  echo "Benötigt: --test oder --install, --head, --name und --version." >&2
  exit 2
fi
command -v curl >/dev/null || { echo "curl wird benötigt." >&2; exit 1; }
java_major() {
  java -version 2>&1 | awk -F'"' '/version/ {split($2, v, "."); print (v[1] == "1" ? v[2] : v[1]); exit}'
}
if ! command -v java >/dev/null || [ "$(java_major)" -lt 21 ]; then
  if [ "$MODE" = "--test" ]; then
    echo "Java 21 oder neuer wird für den Verbindungstest benötigt." >&2
    exit 1
  fi
  command -v sudo >/dev/null || { echo "sudo wird benötigt." >&2; exit 1; }
  echo "Installiere Java 21 für den Worker."
  if command -v apt-get >/dev/null; then
    sudo apt-get update -qq
    sudo apt-get install -y openjdk-21-jre-headless
  elif command -v dnf >/dev/null; then
    sudo dnf install -y java-21-openjdk-headless
  elif command -v pacman >/dev/null; then
    sudo pacman -Sy --noconfirm jre21-openjdk-headless
  else
    echo "Java 21 bitte zuerst selbst installieren." >&2
    exit 1
  fi
  if ! command -v java >/dev/null || [ "$(java_major)" -lt 21 ]; then
    echo "Java 21 ist nicht als Standard verfügbar." >&2
    exit 1
  fi
fi
[ -t 0 ] || { echo "Bitte den Befehl in einem interaktiven Terminal ausführen." >&2; exit 1; }
read -r -s -p "Node-Secret aus dem Panel: " SECRET
echo
[ -n "$SECRET" ] || { echo "Secret fehlt." >&2; exit 1; }
TMP="$(mktemp -d)"
trap 'rm -f "$TMP/NexoNet.jar" "$TMP/install.sh"; rmdir "$TMP"' EXIT
curl -fsSL "https://github.com/JadnK/NexoNet/releases/download/v$VERSION/NexoNet.jar" -o "$TMP/NexoNet.jar"
INSECURE_ARG=()
if [ "$INSECURE" -eq 1 ]; then
  echo "Warnung: WS ist unverschlüsselt; nur über ein geschütztes VPN verwenden." >&2
  INSECURE_ARG=(--allow-insecure-cluster)
fi
printf '%s\n' "$SECRET" | java -cp "$TMP/NexoNet.jar" de.jadenk.nexonet.node.cluster.WorkerProbe "$HEAD" "$NODE" "${INSECURE_ARG[@]}"
if [ "$MODE" = "--install" ]; then
  command -v sudo >/dev/null || { echo "sudo wird benötigt." >&2; exit 1; }
  read -r -p "Private IP dieser Worker-Node (VPN/VLAN): " INTERNAL_HOST
  [ -n "$INTERNAL_HOST" ] || { echo "Private IP fehlt; Installation abgebrochen." >&2; exit 1; }
  curl -fsSL "https://raw.githubusercontent.com/JadnK/NexoNet/v$VERSION/packaging/install.sh" -o "$TMP/install.sh"
  printf '%s\n' "$SECRET" | sudo bash "$TMP/install.sh" --worker --head "$HEAD" --name "$NODE" --internal-host "$INTERNAL_HOST" --jar "$TMP/NexoNet.jar" "${INSECURE_ARG[@]}"
fi
unset SECRET

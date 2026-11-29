# TU-06c · Container-Abnahme am 29.11.2026

Produktstand `904076d`. Ubuntu 24.04 unter WSL2, Podman 4.9.3 rootless,
Cgroup v2 mit systemd. Der Startdienst lief als Nicht-root-Prozess unter
Linux. Die HTTPS-Bridge lief als UID 65532 im Container. Der Prüflauf
übernimmt Netzwerk, Entrypoint, Benutzer, Härtung und Mounts aus der
gerenderten Produktions-Compose-Konfiguration und startet die Bridge
damit über Podman. Die beiden Prozesse verwendeten dasselbe JAR.

Auf `2360063` blieb der Worker nach Überschreiten der Ausgabegrenze
in Podmans Zustand `stopping`. Die Standardwartezeit von Podman und
die Frist des Startdiensts für Runtime-Befehle betrugen beide 10 Sekunden.
Mit `podman rm --force --time=0` sendet Podman beim Entfernen sofort
SIGKILL. Der Prüflauf kontrolliert die Entfernung und einen
anschließenden erfolgreichen Aufruf.

## Reproduktion

Der Prüflauf benötigt Java 21, Rootless-Podman mit Cgroup-v2-Delegation,
Docker Compose für das Rendern der Konfiguration, Python ab 3.11, GCC,
OpenSSL und `setfacl`. Das Startdienst-JAR bauen und in ein lokal verfügbares Bridge-Laufzeitimage
mit `tini` und `curl` unter `/app/keplura-server.jar` übernehmen.
Für diesen Lauf wurde das Laufzeitimage aus der
[Compose-Prüfung vom 28.11.](../20261128-tu06c-container/README.md)
mit dem frisch gebauten JAR aktualisiert. Der Prüflauf vergleicht die
JAR-Prüfsummen und protokolliert Podman-Version sowie die Image-Digests.

```bash
mvn -B -q -f server/pom.xml -DskipTests package
podman pull docker.io/library/busybox@sha256:66a6306db78bf2dbf3487f293aa8d6990d8e506fdffab9cc43fe422becf886e4
podman pull docker.io/library/python@sha256:1475c4f5b6bcb7d35e57661d6f5d7429ec4041275633c15f2b49350ac898276d
podman pull docker.io/library/node@sha256:873f586f3794f52281bd039bf02c048a0be08fde619338f9941bad1eb6b34530

test_dir=$(mktemp -d)
cp server/target/keplura-server-0.1.0.jar "$test_dir/keplura-server.jar"
cat > "$test_dir/Containerfile" <<'EOF'
FROM docker.io/library/keplura-tu06c-mount-fixture@sha256:daaeb5aebf7cea3d68292c363a92f1545889747f16a9d150fbb8cec1679d0913
COPY keplura-server.jar /app/keplura-server.jar
EOF
podman build --pull=never -t localhost/tu06c-bridge:local "$test_dir"

fs_build=$(mktemp -d)
cat > "$fs_build/Containerfile" <<'EOF'
FROM docker.io/library/node@sha256:873f586f3794f52281bd039bf02c048a0be08fde619338f9941bad1eb6b34530
RUN npm install --prefix /app --save-exact --ignore-scripts --no-audit --no-fund @modelcontextprotocol/server-filesystem@2.4.1
EOF
podman build --pull=never -t localhost/tu06c-filesystem:2.4.1 "$fs_build"
fs_digest=$(podman image inspect localhost/tu06c-filesystem:2.4.1 --format '{{.Digest}}')

set -o pipefail
python3 -u server/src/test/tu06c/container_acceptance.py \
  --jar server/target/keplura-server-0.1.0.jar \
  --bridge-image localhost/tu06c-bridge:local \
  --probe-image docker.io/library/busybox@sha256:66a6306db78bf2dbf3487f293aa8d6990d8e506fdffab9cc43fe422becf886e4 \
  --python-image docker.io/library/python@sha256:1475c4f5b6bcb7d35e57661d6f5d7429ec4041275633c15f2b49350ac898276d \
  --filesystem-image "localhost/tu06c-filesystem@$fs_digest" \
  | tee container.log
```

## Abdeckung

| Kriterien | Prüfung |
|---|---|
| B1–B4 | Zugriff auf Schlüsseldateien und Eltern-`/proc`, zwei Bridge-Adressen, Keplura- und DB-Zielports, Gateway, Hostname, Metadaten und Internet. Die Keplura- und DB-Adressen stammen aus dem Dokumentationsnetz. Seccomp sperrt bereits `socket()`. |
| B5 | Gültige Deklaration mit zusätzlichem Netzfeld auf beiden Ebenen abgewiesen. Kein Listener und null Worker-Starts laut Podman-Ereignissen. Die spätere Relay-Funktion bleibt eine eigene Aufgabe. |
| B6–B9 | Zwei aktive Worker mit getrennten PID-Namespaces und Arbeitsverzeichnissen. Reale Daemon-Lebensdauer nach DELETE, Frist und SIGKILL des Startdiensts. Kontrollworker einer zweiten Instanz. Ausführung eines setuid-Programms unter UID 65534 mit unveränderter effektiver UID. |
| B10–B11 | Worker-Schreibgrenzen und Bridge-Mounts per Inspect. Beide Worker-Obergrenzen, begrenzte Prozesslast bis EAGAIN, cgroup-OOM, ENOSPC, Ausgabegrenze und hängende Aufrufe. Eine Kontrollsitzung antwortet wieder. |
| B12–B16 | JSON-RPC mit unveränderten Sonderzeichen, Autorisierung und Sitzungsbindung. Feste Fehler für ungültige Antworten und reflektierte Zugangsdaten. `McpSchemaFailClosedTest` prüft zusätzlich Fingerprint, Modellantwort, Karte und Audit. `McpToolAdapterTest` und `McpClientTest` prüfen, dass allein die gespeicherte Admin-Konfiguration den Bridge-Modus aktiviert. |
| B17–B19 | Bridge-Umgebung und Bind-Mounts, Worker-Digest und aktive Härtung. Startaufträge mit Zusatzfeldern sowie abgewiesene Startdienst-Schlüssel. Sitzungsgebundenes stdio mit Größen- und Zeitgrenzen. |
| Dateisystemserver | Echtes `@modelcontextprotocol/server-filesystem` 2.4.1 im gepinnten Image mit Node 24.22.3. Initialisierung, Werkzeugliste und `list_directory(/work)` mit wirksamem Seccomp-Profil. |

Die Docker-Hub-Variante `mcp/filesystem` aus der Vorprobe handelte
MCP `2024-11-05` aus. Der Abnahmelauf verwendet das npm-Paket 2.4.1 mit
MCP `2025-06-18`.

[Konsolenausgabe](container.log)

Die vollständige lokale Linux-CI auf `904076d` endete mit Exit 0.
Der Lauf verwendete UID 1500 und `acl` 2.3.2. Ein früherer Anlauf
endete beim Anlegen des npm-Caches. Für den Wiederholungslauf wurden
die Besitzrechte des Home-Verzeichnisses im CI-Container korrigiert.
[CI-Matrix](../20261129-151547/MATRIX.md) · [CI-Protokoll](../20261129-151547/ci-local.log)

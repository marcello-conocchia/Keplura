# TU-06f · Container-Abnahme am 30.11.2026

Ubuntu 24.04 unter WSL2, Podman 4.9.3 rootless, cgroup v2 mit systemd. Der
Startdienst lief als Nicht-root-Prozess unter Linux, die Worker und
Weiterleiter in rootless Pods. Die Relay-Abnahme lief auf dem Produktstand
`bff2b06` nach Prüfrunde 1 (JAR sha256
`3951ab980721717030fbc7eb44a14fc7a85ce465d3493de25e1542fe383ddeb2`). Die erneute
TU-06c-Abnahme lief auf `80ced39` (JAR sha256
`9162bf586f9ac2ac0bd0af1bab8c2b23703e274c5079d372126717ec39500733`). Seitdem
änderte sich nur `EgressRelay`, das Worker ohne Freigabe nicht verwenden.

## Reproduktion

Voraussetzungen wie bei der [TU-06c-Abnahme](../20261129-tu06c-container/README.md),
zusätzlich Zugang zu `api.github.com`, `www.github.com`, `github.com` und
`example.com` vom Host. Das Relay-Image entsteht aus dem lokalen Bridge-Image
der TU-06c-Abnahme mit dem frisch gebauten JAR. Der echte Server ist
`mcp-server-fetch` 2025.4.7 aus PyPI. Weil die aktuelle `mcp`-Bibliothek 2.x
nicht mehr zu diesem Paket passt, ist sie auf `mcp<2` gepinnt.

```bash
mvn -B -q -f server/pom.xml -DskipTests package
bash server/src/test/tu06f/run.sh "$PWD" <ausgabeverzeichnis>
```

Für die erneute TU-06c-Abnahme mit demselben JAR galt der Aufruf aus deren
Nachweis, mit dem Bridge-Image aus dem lokalen Mount-Fixture und dem neuen JAR.

## Images

| Rolle | Image |
|---|---|
| Limits-Probe | `docker.io/library/busybox:1.37@sha256:a7dbc319b1438115a207e11930dc4bb3e643dcb3ec0bdd694bb36cd8fad289ec` |
| Python-Basis | `docker.io/library/python:3.12-slim-bookworm@sha256:44cf1793efa7c7a476bb0f2cff81443f4a072c90c1cb127e2924933daa3e8c64` |
| Prüf-Worker | `localhost/tu06f-probe@sha256:23fc1c03bdee62f259a484acc998843b3a690c45070036aa75783bcb19f45a1c` |
| Weiterleiter | `localhost/tu06f-relay@sha256:a88a4c690375cf31fdf1a2f9ba67a5069af4fbc7fe7344ed4758449f39cf3678` |
| mcp-server-fetch | `localhost/tu06f-fetch@sha256:377f148aa905c53b07c3dd647e672b5e95e304f2a6f2b9f5842cee9440acb386` |

## Abdeckung

| Kriterien | Prüfung im Container ([Konsolenausgabe](container.log)) |
|---|---|
| Pod | Pod teilt nur `net`, Infra-Netz `none`, Weiterleiter mit genau einem Bind-Mount `/relay` read-only, Worker ohne Bind-Mounts, beide read-only und ohne Capabilities |
| R1, R3 | Andere Hosts und Ports, IP-Literale, `localhost` und interne Namen mit 400/403 abgewiesen |
| R4 | `www.github.com` leitet auf `github.com` weiter, das folgende `CONNECT` wird abgewiesen |
| R5 | Fremde SNI beendet den Tunnel, Klartext bekommt keine Antwort |
| R8, B2–B4 | Direkte Verbindungen zu Internet, DNS, Metadaten, Gateway und Host scheitern (`ENETUNREACH`), DNS-Auflösung scheitert, nur `lo` vorhanden |
| R9 | `example.com` nur aus dem Server mit dieser Freigabe, die andere Sitzung erhält 403 |
| R10, B6, B9, B10 | Worker als UID 65534, `NoNewPrivs=1`, `CapEff=0`, Root read-only, kein `/relay`, Weiterleiter unsichtbar, `AF_UNIX` und `AF_NETLINK` gesperrt |
| R11 | 8 Tunnel je Sitzung, der 9. erhält 503, danach wieder frei. Leerlaufender Tunnel nach 15 s geschlossen |
| B7, B11 | Worker-Limits wie in TU-06c, Datei einer Sitzung in anderer und späterer Sitzung unsichtbar |
| R15 | 29 Protokollzeilen, nur freigegebene Ziele benannt, synthetisches Geheimnis aus Hostname, `Proxy-Authorization` und Nutzdaten fehlt |
| R16 | Worker ohne Freigabe: keine Proxy-Variablen, `AF_INET` gesperrt, kein Pod |
| R17 | SIGKILL des Startdiensts, nach dem Neustart sind Pod, Container und Relay-Verzeichnisse entfernt |
| AC 4 | `mcp-server-fetch` lädt `https://example.com/` über das Relay. `https://www.iana.org/` wird abgewiesen |

R2, R6, R7, R12–R14 und die Grenzen für Datenmenge, Zeilen- und
ClientHello-Größe prüfen `EgressRelayTest` und `RelayDeclarationTest`.

## TU-06c unverändert

Die unveränderte TU-06c-Abnahme lief mit demselben JAR vollständig grün,
B1–B19 und `server-filesystem` ([Konsolenausgabe](tu06c-rerun.log)). Damit ist
der Weg für Worker ohne Freigabe unverändert nachgewiesen.

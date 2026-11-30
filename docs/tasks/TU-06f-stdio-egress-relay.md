# TU-06f — Netzfreigaben für stdio-Worker über ein Relay (B5)

Status: **Abgeschlossen mit PR #46 (Squash-Merge 448ac74, 30.11.2026).** Prüfrunde 1 mit einem Major und zwei Minor, behoben in bff2b06; Nachprüfung bestanden. Container-Abnahme R1–R17 und erneute TU-06c-Abnahme bestanden: `ci/evidence/20261130-tu06f-container/`. Folgeaufgabe aus [TU-06c](TU-06c-isolated-stdio-bridge.md) (PO 28.11.2026: „B5 und das Relay kommen als eigene Klasse-A-Aufgabe danach“). PO 29.11.2026 im Chat: Start der Entwicklung, unabhängige Prüfung (Code + Security) durch getrennte Agenten, Rollen wieder getauscht. PO-Entscheidungen 1 und 2 am 29.11.2026 getroffen (je A, siehe unten). PO 30.11.2026 („fang an“): Umsetzung beginnt ohne abgeschlossene Vorabprüfung; der Entwurf geht zusammen mit dem Code in die Prüfung.

Klasse A: ausgehende Verbindungen aus fremdem Code (SSRF-Fläche), Prozessisolation, neue Deploy-Bestandteile.

## Ziel

Ein stdio-Worker aus TU-06c hat kein Netz. Manche Werkzeuge brauchen aber einen bestimmten Internetdienst, zum Beispiel `api.github.com`. Mit dieser Aufgabe darf ein Worker genau die Ziele erreichen, die für seinen Server im Deployment freigegeben sind, und sonst nichts. Alle Grenzen aus TU-06c bleiben bestehen. Worker ohne Freigabe verhalten sich unverändert.

## Scope

- **Freigabe nur im Deployment:** In der Worker-Deklaration (`workers.json`) bekommt ein Server optional eine Liste `egress` mit exakten Hostnamen und Ports, zum Beispiel `{"host": "api.github.com", "port": 443}`. Wildcards, IP-Literale und Ports außerhalb der Liste gibt es nicht. Startauftrag, Bridge, Keplura-Server und Admin-Oberfläche können die Liste nicht ändern (wie B18).
- **Kein eigenes Netz für den Worker:** Der Worker bleibt in einem Netz-Namensraum ohne Außenverbindung. Erreichbar ist nur ein Weiterleiter auf `127.0.0.1` in seinem eigenen Namensraum.
- **Relay prüft jede Verbindung:** Der Worker spricht HTTP `CONNECT host:port` mit dem Weiterleiter. Das Relay im Startdienst prüft Host und Port gegen die Freigabe dieses Servers. Es löst den Namen selbst auf, akzeptiert nur öffentliche Adressen und verbindet sich mit genau der geprüften Adresse. Nur TLS ist erlaubt. Der SNI-Name im ersten TLS-Paket muss dem freigegebenen Host entsprechen, sonst wird nichts zum Ziel gesendet.
- **Grenzen:** Gleichzeitige Tunnel, Bytes, Verbindungsaufbau und Leerlauf sind je Sitzung begrenzt. Das Sitzungsende schließt alle Tunnel.
- **Protokoll ohne Nutzdaten:** Je Verbindung werden Server, Host, Port, Entscheidung und Byte-Anzahl festgehalten. Inhalte, Header und Zugangsdaten werden nie protokolliert.

## Architekturvorschlag für die Vorabprüfung

**Pod je Sitzung mit Weiterleiter.** Für einen Server mit `egress` startet der Startdienst statt eines einzelnen Containers einen rootless Podman-Pod mit `--network=none`. Der Pod teilt nur den Netz-Namensraum. Dieser enthält nur Loopback.

- **Worker-Container:** Er hat dieselbe Härtung wie in TU-06c. Das Seccomp-Profil erlaubt `socket` nur für `AF_INET` und `AF_INET6`, alle anderen Familien bleiben gesperrt, ebenso `io_uring`. Der Startdienst setzt `HTTPS_PROXY`, `HTTP_PROXY`, `https_proxy`, `http_proxy` und `NODE_USE_ENV_PROXY=1` fest auf `http://127.0.0.1:3128`. Diese Namen und `NO_PROXY`/`no_proxy`/`ALL_PROXY` sind in der Deklaration verboten.
- **Weiterleiter-Container:** Er läuft in eigenem PID-Namensraum unter anderer UID, ohne Capabilities, mit Read-only-Root und per Digest gebundenem Image (`relayImage`, z. B. das Bridge-Image). Er lauscht auf `127.0.0.1:3128` und reicht jede Verbindung unverändert über einen Unix-Socket an das Relay weiter. Dieser Socket liegt in einem Verzeichnis je Sitzung, das nur in diesen Weiterleiter eingebunden ist. Er selbst prüft nichts und kennt keine Freigaben.
- **Relay im Startdienst:** Es läuft auf dem Host unter dem Startdienstkonto. Über welchen Socket eine Verbindung kommt, legt Sitzung und Server fest. Es gibt kein Feld, das der Worker fälschen könnte. Das Relay
  1. liest eine `CONNECT`-Zeile mit Größengrenze, normalisiert den Host (Kleinschreibung, abschließender Punkt, nur LDH-Zeichen, kein Userinfo, keine IP-Form) und lehnt alles außer exakten Freigaben mit festem `403` ab;
  2. löst den Namen auf und lehnt ab, wenn **irgendeine** Adresse nicht öffentlich ist (`SsrfGuard.publicRouteAllowed`, inklusive der eingebetteten IPv4-Formen aus TU-04e);
  3. antwortet `200`, liest den TLS-ClientHello mit Größengrenze und prüft die SNI. Fehlt sie, weicht sie ab oder ist es kein TLS, schließt es ohne Verbindung zum Ziel;
  4. verbindet sich mit `Proxy.NO_PROXY` und Zeitlimit mit der geprüften Adresse, sendet den gepufferten ClientHello und reicht danach Bytes in beide Richtungen mit Grenzen durch.
- **Lebensdauer:** Pod, Worker, Weiterleiter und Socket-Verzeichnis tragen Instanz- und Sitzungslabels. Sitzungsende, Frist, Kanalverlust und Neustart entfernen alles wie in TU-06c (B8).

**Umsetzung (Abweichungen und Details):**
- Pod-Mitglieder erhalten `--ipc=private` statt `--ipc=none`, weil Podman `ipc=none` in Pods ablehnt. Der IPC-Namensraum bleibt je Container getrennt, der Pod teilt nur `net`.
- Der Startdienst prüft vor dem Start des Workers per Inspect, dass der Pod nur `net` teilt, das Infra-Netz `none` ist, der Worker im Netz des Infra-Containers läuft und der Weiterleiter genau einen schreibgeschützten Bind-Mount `/relay` hat. Der Worker startet erst, wenn der Weiterleiter seine Bereitschaft meldet.
- Der Weiterleiter läuft als UID 65533 mit dem festen Befehl `<program> … -jar /app/keplura-server.jar --mcp-relay-forwarder`. Das Socket-Verzeichnis je Sitzung hat Modus `0711`, der Socket `0666`. Das Relay-Wurzelverzeichnis muss dem Startdienstkonto gehören und genau `0700` haben, sonst startet der Dienst nicht.
- ClientHellos mit `encrypted_client_hello` werden abgewiesen, weil der innere Name verborgen wäre.
- Beim Neustart entfernt der Startdienst zuerst Pods, dann Container seiner Instanz und leert das Relay-Wurzelverzeichnis.

**Nach Prüfrunde 1 (30.11.2026):** Befund 1 (Major, nicht global routbare IPv6-Bereiche wie `2001:db8::/32` passierten die gemeinsame Public-Route-Regel) ist im Relay durch die zusätzliche Regel in R2 behoben. Die gemeinsame Regel in `SsrfGuard` bleibt in diesem PR unverändert. Befund 2 (Minor): Das Protokoll nennt Bytes je Verbindung (`bytes`) und die Sitzungssumme (`session_bytes`). Befund 3 (Minor): Eigene Tests für hängende Auflösung, unvollständigen ClientHello und den gemeinsamen Verbindungsaufbau über mehrere Adressen.

**Verworfene Alternativen:**
- *Internes Podman-Netz mit Proxy-Container:* Mehrere Worker im gleichen Netz könnten sich erreichen (B6). Ein Netz je Sitzung ist schwerer und lässt DNS und Gateway als zusätzliche Fläche offen.
- *Normales Podman-Netz (pasta/slirp4netns) mit Filter:* Volles Netz im Worker, die Freigabe hinge an Paketfiltern im Benutzer-Namensraum. Das ist schwer zu prüfen.
- *Proxy nur über Unix-Socket im Worker:* Gängige HTTP-Clients unterstützen keinen Proxy über Unix-Sockets. Der Worker bräuchte dann auch Zugriff auf `AF_UNIX`.
- *TLS-Aufbruch im Relay:* Damit ließen sich Host-Header und Inhalte prüfen. Das bräuchte aber eine eigene CA im Worker, widerspricht Zertifikats-Pinning und macht das Relay zum Träger aller Klartexte. Siehe PO-Entscheidung 1.

## PO-Entscheidungen vor dem Hauptteil

**Entschieden am 29.11.2026 im Chat („Ja, beide A“):** 1 = A, 2 = A.

1. **Restrisiko Datenabfluss an ein freigegebenes Ziel.** Ein bösartiger Worker kann Daten, die er in seiner Sitzung sieht, an ein freigegebenes Ziel senden, etwa in ein fremdes Repository bei GitHub. Bei Diensten hinter gemeinsamen CDNs kann er unter Umständen auch einen anderen Host im TLS-Inneren ansprechen (Domain Fronting). Ohne TLS-Aufbruch lässt sich das technisch nicht verhindern.
   - **A (empfohlen):** Restrisiko akzeptieren und begrenzen: nur exakte Hosts, SNI-Pflicht, Byte- und Zeitgrenzen, Protokoll je Verbindung, Warnhinweis im Deployment-Handbuch, dass jede Freigabe dem Werkzeug Senden an diesen Dienst erlaubt.
   - B: TLS-Aufbruch mit eigener CA (siehe verworfene Alternativen).
   - C: Kein Relay, Worker bleiben ohne Netz.
2. **Wo die Freigaben stehen.**
   - **A (empfohlen):** Nur im Deployment (`workers.json`), wie Programm und Image. Admins in der Oberfläche sehen sie nicht und können sie nicht ändern. Eine Änderung ist ein Betriebsvorgang.
   - B: Zusätzlich in der Admin-Oberfläche pflegbar. Das bringt mehr Bedienkomfort, aber einen neuen Weg vom Server zum Startdienst, der eigens abgesichert und geprüft werden muss.

## Bedrohungen und Pflichttests

Es gilt dieselbe Regel wie in TU-06c: Jede Zeile braucht mindestens einen Test, der ohne die Abwehr rot wäre. „Container“ heißt rootless Podman mit cgroup v2. Neue Angriffe kommen in diese Tabelle. B1–B4 und B6–B19 aus TU-06c bleiben Pflicht und werden für einen Worker mit Freigabe erneut ausgeführt.

**Angreifer:** wie in TU-06c, also ein bösartiges stdio-Programm oder eines, das über Prompt-Injection gesteuert wird. Neu ist ein Programm, das die Freigabe als Sprungbrett nutzen will.

| # | Angriff | Erwartete Abwehr | Pflichttest |
|---|---|---|---|
| R1 | `CONNECT` zu einem nicht freigegebenen Host oder Port | Fester `403`, keine Auflösung, keine Verbindung | Unit: Liste von Hosts und Ports, Zähler für Auflösungen und Verbindungen bleibt 0. Container: Worker mit Freigabe A erreicht B nicht |
| R2 | Freigegebener Name löst ganz oder teilweise auf eine interne, reservierte, eingebettete oder nicht global routbare Adresse auf (zweite Adresse, DNS-Rebinding, Dokumentations- und Sonderbereiche) | Ablehnung, sobald eine Adresse nicht öffentlich ist: gemeinsame Public-Route-Regel plus IPv6 nur aus `2000::/3` ohne `2001::/23`, `2001:db8::/32`, `3fff::/20` sowie ohne die IPv4-Sonderbereiche `192.0.0.0/24`, `192.0.2.0/24`, `192.88.99.0/24`, `198.51.100.0/24`, `203.0.113.0/24`. Die Verbindung geht nur an die geprüfte Adresse | Unit mit austauschbarem Resolver: gemischte Antworten, `::ffff:10.0.0.1`, `64:ff9b::a00:1`, Dokumentations-, Teredo-, Benchmark- und Multicast-Bereiche, wechselnde Antworten zwischen Prüfen und Verbinden. Zielzähler bleibt 0. Gewöhnliche öffentliche IPv4- und IPv6-Adressen bleiben erlaubt |
| R3 | Schreibvarianten im `CONNECT`: IP-Literal, dezimale oder hex IP, `[::1]`, Großschreibung, abschließender Punkt, Userinfo, Prozentkodierung, IDN, Port mit Vorzeichen oder führenden Nullen, absolute Form statt `CONNECT` | Strenge Syntax, feste Normalisierung, IP-Formen nie erlaubt, sonst `400`/`403` | Unit: Tabelle mit allen Varianten |
| R4 | Weiterleitung von einem freigegebenen Ziel auf ein anderes | Jede neue Verbindung ist ein eigenes `CONNECT` und wird erneut geprüft | Container: Testserver hinter Freigabe leitet auf nicht freigegebenen Host weiter, der Folgeaufruf scheitert |
| R5 | Tunnel ohne TLS, ohne SNI oder mit anderer SNI | Prüfung des ClientHello vor dem Verbindungsaufbau, sonst Abbruch | Unit: Klartext, ClientHello ohne SNI, abweichende SNI, übergroßer und fragmentierter ClientHello. Zielzähler bleibt 0 |
| R6 | Domain Fronting bei passender SNI | Ohne TLS-Aufbruch nicht verhinderbar, Restrisiko gemäß PO-Entscheidung 1 | Doku: Hinweis im Deployment-Handbuch |
| R7 | Datenabfluss an ein freigegebenes Ziel | Restrisiko gemäß PO-Entscheidung 1. Byte-Grenze je Sitzung, Protokoll je Verbindung mit Bytes dieser Verbindung und der Sitzung | Unit: Byte-Grenze schließt den Tunnel. Protokolleintrag ohne Nutzdaten, Bytes je Tunnel und Sitzungssumme stimmen |
| R8 | Worker mit Freigabe erreicht anderes als den Weiterleiter: Bridge, Keplura, Datenbank, Host, Gateway, Metadaten, DNS, andere Sitzungen, Relay-Socket | Netz-Namensraum nur mit Loopback, Relay-Socket nur im Weiterleiter | Container: B2–B4 mit Freigabe erneut. Direkte Verbindung zu jedem Ziel ohne Proxy scheitert. Auflösung über DNS scheitert |
| R9 | Sitzung A nutzt die Freigabe von Server B oder den Tunnel einer anderen Sitzung | Socket-Verzeichnis je Sitzung, Freigabe hängt am Socket, nicht an Feldern | Container: zwei Sitzungen verschiedener Server, Kreuzzugriff scheitert |
| R10 | Worker greift den Weiterleiter an: Dateien, `/proc`, Signale, Socket-Verzeichnis | Eigener PID-Namensraum, andere UID, keine Capabilities, nur Netz geteilt | Container: Worker sieht den Prozess nicht, kann ihn nicht beenden, liest das Socket-Verzeichnis nicht |
| R11 | Erschöpfung: viele Tunnel, langsamer Aufbau, Leerlauf, große Mengen | Höchstens 8 Tunnel je Sitzung, Anfrage, Auflösung, ClientHello und Verbindungsaufbau je 5 s, Leerlauf 15 s, 32 MiB je Sitzung, `CONNECT`-Zeile 1 KiB, ClientHello 16 KiB | Unit und Container: jede Grenze einzeln. Kontrollsitzung antwortet danach |
| R12 | Deklaration setzt eigene Proxy-Variablen, `NO_PROXY` oder zielt mit Freigaben auf IP-Literale, Wildcards oder interne Namen | Reservierte Variablen verboten. `egress` nur mit gültigen Hostnamen und Ports, höchstens 16 Einträge, sonst startet der Startdienst nicht | Unit: jede ungültige Form verweigert den Start des Dienstes |
| R13 | Startauftrag oder Bridge versucht Freigaben zu setzen oder zu erweitern | Startauftrag unverändert nur mit Servername und Sitzung (B18) | Unit: zusätzliches Feld `egress` im Startauftrag abgelehnt, null Starts |
| R14 | Relay nutzt Proxy-Einstellungen des Startdienstes oder folgt selbst Umleitungen | `Proxy.NO_PROXY`, reiner Byte-Tunnel ohne HTTP-Auswertung nach `200` | Unit: gesetzte Proxy-Systemeigenschaften werden ignoriert |
| R15 | Protokoll oder Fehler enthalten Nutzdaten, Header (z. B. `Proxy-Authorization`) oder Sitzungsschlüssel | Feste Fehlertexte, Protokoll nur mit Server, Host, Port, Entscheidung und Bytes | Unit und Container: synthetisches Geheimnis in `CONNECT`-Headern und Nutzdaten taucht in Logs und Fehlern nicht auf |
| R16 | Worker ohne `egress` bekommt durch die Änderung Netz | Ohne `egress` gilt der Weg aus TU-06c unverändert, mit vollständiger `socket`-Sperre | Unit und Container: Worker ohne Freigabe hat weiterhin `socket`-Sperre und keinen Weiterleiter |
| R17 | Absturz oder Neustart lässt Pod, Weiterleiter oder Socket-Verzeichnis zurück | Labels für alle Teile, Aufräumen vor Annahme neuer Starts | Container: SIGKILL des Startdiensts, nach dem Neustart sind alle Teile der eigenen Instanz entfernt |

## Non-Goals

- kein TLS-Aufbruch, keine Inhaltsprüfung (siehe PO-Entscheidung 1);
- keine Wildcards, keine IP-Freigaben, kein Klartext-HTTP, kein UDP/QUIC;
- keine Pflege der Freigaben in der Admin-Oberfläche (PO-Entscheidung 2 = A);
- keine Netzfreigabe für andere Adapter, keine IP-Bindung für den MCP-HTTP-Client (eigene Folgeaufgabe);
- kein Release/Deployment.

## Acceptance Criteria

1. Die PO-Entscheidungen 1 und 2 sind getroffen und in dieser Spec vermerkt (29.11.2026: je A).
2. R1–R17 haben grüne Pflichttests. Die Container-Tests stehen mit Befehlen, Ausgaben, Image-Digests und Podman-Version unter `ci/evidence/<datum>-tu06f-container/`.
3. B1–B4 und B6–B19 aus TU-06c sind für einen Worker mit Freigabe im Container erneut grün. Für einen Worker ohne Freigabe ist der TU-06c-Weg unverändert.
4. Ein echter stdio-Server mit Netzbedarf erreicht im Container über das Relay genau seinen freigegebenen Dienst. Ein Testdienst genügt, wenn ein öffentlicher Dienst Zugangsdaten bräuchte.
5. Das Deployment-Handbuch beschreibt `egress`, `relayImage`, die Grenzen und das Restrisiko aus PO-Entscheidung 1.
6. Einmal lokale Linux-CI am Ende als Nicht-root mit acl. Unabhängiges Code- und Security-Review gemäß AGENTS.md.

## Workspace

Eigener Worktree auf Branch `feat/tool-use-relay` ab main (672b5e7). Draft-PR, kein Merge durch die Entwicklung.

# TU-07e2 — Open Terminal: Arbeitsumgebung mit Shell im isolierten Server-Container

Status: **Phase 1 (Bauweise und Testplan) freigegeben und auf main** ([Entwurf](TU-07e2-design.md), PR #55, Squash-Merge a82336e; Code- und Security-Review „Freigabe mit Anmerkungen“ auf 340384d, PO 04.12.2026). Voraussetzung für Phase 2: Fix für Werkzeugdaten bei Bereichs- und Org-Löschung (PR #57). Phase 2 (Hauptteil) in Arbeit auf Branch `claude/brave-newton-btphuj` (Stand 10.12.2026): Server-Teil und Paketquellen über das Relay (T5) umgesetzt; offen ist der Container-Nachweis im echten rootless Podman (`TerminalContainerAcceptanceTest`, `TerminalPackageSourceAcceptanceTest`). Zweiter Schritt von TU-07e ([Zerlegung](../TOOL_USE_PLAN.md#tu-07-zerlegung)) nach [TU-07e1](TU-07e1-client-code-interpreter.md). Die Oberfläche mit Dateibrowser und Terminalansicht folgt als TU-07e3.

PO-Entscheidungen:
- 02.12.2026: Open Terminal kommt mit in TU-07e; Freigabe **nur über einen Org-Schalter**, ohne Einzelbestätigung.
- 03.12.2026, „Paketquellen optional“: **Standard ohne Netz.** Paketquellen wie PyPI kann nur das Deployment über das Relay aus [TU-06f](TU-06f-stdio-egress-relay.md) freigeben, als exakte Hosts. Restrisiko wie in TU-06f: Daten können an genau diese Hosts abfließen.
- 03.12.2026, „Je Chat, befristet“: **eine Umgebung je Chat.** Der Container stoppt nach 15 Minuten Leerlauf. Die Dateien bleiben mit Kontingent bis zu 7 Tage nach der letzten Nutzung erhalten, oder bis der Chat gelöscht wird.

Implementierung und unabhängige Prüfung (Code + Security) laufen getrennt.

Klasse A: Ausführung von modellgeschriebenen Befehlen auf dem Server-Host (im Container), Prozessisolation, Netzgrenzen, neue Deploy-Bestandteile, Aufbewahrung interner Daten.

## Ziel

Das Modell bekommt eine echte Arbeitsumgebung, nicht nur Python im Client: eine Shell in einem Linux-Container mit gängigen Werkzeugen (Python, Data-Science-Pakete, git, ffmpeg, Build-Tools). Darin kann es Befehle und Skripte ausführen, Dateien anlegen und umwandeln sowie längere Prozesse starten und abfragen. Jede Umgebung gehört genau einem Chat. Sie ist von anderen Chats, Personen, dem Keplura-Server, der Datenbank und dem Host getrennt.

Vergleich: Open WebUI „Open Terminal“ mit `run_command` und `get_process_status` sowie Dateiwerkzeugen. Dort ist die Mehrbenutzer-Trennung im Einzelcontainer ausdrücklich keine Sicherheitsgrenze; Keplura trennt je Chat in eigenen Containern.

## Scope

- **Werkzeuge** über einen eingebauten Adapter der Werkzeugart `terminal`:
  - `run_command(command≤8 000 Zeichen, wait_seconds 0–60)` startet den Befehl in der Umgebung mit `/bin/bash -lc`. Ist er innerhalb von `wait_seconds` fertig, kommen Exit-Code und Ausgabe zurück, sonst eine Prozess-ID.
  - `get_process_status(process_id, wait_seconds 0–60)` liefert Status, Exit-Code und die neue Ausgabe seit der letzten Abfrage (Anfang und Ende, gekürzt wie unten) eines Prozesses dieser Umgebung.
  - `list_files(path)`, `read_file(path, offset, limit)` und `write_file(path, content≤200 000 Zeichen)` arbeiten nur unter `/home/user`.
  - `export_file(path)` gibt bis zu 4 Dateien je Aufruf als Werkzeugartefakte an die Karte, je höchstens 10 MiB und zusammen höchstens 40 MiB je Frage. Die Summe je Frage zählt die Artefakte aller Werkzeuge; die Grenzen der anderen Werkzeuge (5 MiB je Datei, 10 MiB je Frage) bleiben. Geprüft und angezeigt wird nach den Artefaktregeln aus TU-06.
  - Die Wartezeit zählt gegen das gemeinsame Zeitbudget der Runde; `wait_seconds` wird auf das Restbudget gekürzt.
- **Risikoklasse READ ohne Einzelbestätigung** (PO 02.12.2026). Grund: Die Befehle wirken nur in der eigenen Umgebung des Chats; außerhalb ändern sie nichts. Die Karte zeigt Befehl bzw. Pfad und Inhalt immer an. Wie bei `execute_code` werden die Argumente nicht privat markiert.
- **Org-Schalter `terminalEnabled`**, standardmäßig aus. Nur Org-Owner schalten ihn. Jede Änderung wird protokolliert und erhöht eine eigene Revision. Beim Abschalten werden laufende Befehle abgebrochen und alle Container der Org gestoppt; die Dateien folgen der normalen Aufbewahrung. Werkzeugart `terminal` auch in Chat-Auswahl und Modellvorgaben. Angeboten wird das Werkzeug nur, wenn das Deployment den Dienst aktiviert hat.
- **Umgebung je Chat:**
  - Erster Aufruf in einem Chat → der Startdienst legt ein Volume für den Chat an und startet einen Container.
  - Spätere Aufrufe nutzen denselben Container; nach Leerlauf wird er neu gestartet, das Volume bleibt.
  - Der Container stoppt nach 15 Minuten ohne Aufruf; laufende Hintergrundprozesse enden dabei.
  - Das Volume wird gelöscht 7 Tage nach der letzten Nutzung, beim Löschen des Chats oder seines Bereichs, beim Entfernen der Person aus der Org und beim Löschen der Org. Eine Personenlöschung gibt es heute nicht; kommt sie, gilt dasselbe.
  - Frist und Leerlaufzeit sind im Deployment einstellbar, aber höchstens 30 Tage bzw. 60 Minuten.
  - Auch nach einem Neustart des Startdiensts löscht ein Aufräumlauf abgelaufene Volumes.
- **Dateien aus dem Chat:**
  - Anhänge des Chats legt der Server beim ersten Aufruf und bei neuen Anhängen nach `/home/user/uploads/` (schreibgeschützt).
  - Wissensdokumente erreicht die Umgebung nicht.
  - Ergebnisse gehen nur über `export_file` oder als Text zurück.
- **Image:**
  - Eigenes Image `keplura-terminal`, per Digest gebunden, als Nicht-root-Benutzer `user`, ohne setuid-Programme.
  - Python 3, numpy, pandas, matplotlib, scipy, openpyxl, python-docx, python-pptx, git, curl, ffmpeg, build-essential.
  - Die Entwicklung legt die endgültige Liste und die Imagegröße fest und dokumentiert sie.
  - `pip install --user` funktioniert nur, wenn Paketquellen freigegeben sind.
- **Netz:**
  - Standard `network=none`.
  - Optional gibt eine Deklaration im Deployment exakte Paketquellen frei (z. B. `pypi.org:443`, `files.pythonhosted.org:443`, `registry.npmjs.org:443`). Dann läuft die Umgebung als Pod mit Weiterleiter über das Relay aus TU-06f, mit allen Regeln von dort: exakte Hosts, nur TLS, SNI-Pflicht, öffentliche Adressen, Grenzen je Sitzung, Protokoll ohne Nutzdaten.
  - Keine Freigabe über die Admin-Oberfläche (PO 29.11.2026).
- **Grenzen je Umgebung:**
  - CPU, Speicher (Vorschlag 1 CPU, 2 GB), Prozesse und Kontingent des Volumes (Vorschlag 2 GB).
  - Obergrenzen für gleichzeitig laufende Container je Person, Org und insgesamt sowie für Volumes je Person, Org und insgesamt (endlicher Speicherpool; gestoppte Volumes zählen mit).
  - Ausgabe je Ergebnis höchstens 16 000 Zeichen; bei längerer Ausgabe bleiben Anfang und Ende mit Kürzungsvermerk.
  - Feste Fehlertexte bei Grenzüberschreitung.
- Das Ergebnis gilt als **interner Inhalt** (`internal`), weil die Umgebung Anhänge enthält. Folgeargumente für externe Werkzeuge werden wie in TU-04c behandelt.
- **Bauweise:** Erweiterung des Startdiensts aus TU-06c/f (Härtung, Labels, Aufräumen, Relay). Der Keplura-Server erreicht die Umgebung nur über den Startdienst, nie direkt. Die Entwicklung legt zu Beginn mit einer kurzen Abwägung fest, wie Befehle und Dateien übertragen werden, z. B. ein fester Agent im Container über den stdio-Kanal des Startdiensts oder `exec` der Runtime. Die unabhängige Prüfung bewertet die Abwägung und den Testplan vor dem Hauptteil.
- Berührt die Umsetzung `SsrfGuard.publicRouteAllowed`, kommt der offene Fix für Sonderbereiche wie `2001:db8::/32` mit (PO 30.11.2026).

## Bedrohungen und Pflichttests

Die Angriffe stehen **vor** dem Code fest. Jede Zeile braucht mindestens einen Test, der ohne die Abwehr rot wäre. Tests mit „Container“ laufen im echten rootless Podman als Nicht-root mit der Produktionshärtung; Unit-Tests ersetzen sie nicht. Neue Angriffe, die beim Bauen auffallen, kommen in diese Tabelle.

**Angreifer:** Prompt-Injection über Anhänge, Webinhalte oder Werkzeugergebnisse, die das Modell beliebige Befehle schreiben lässt; eine Person, die Befehle direkt vorgibt; Schadcode in installierten Paketen.

| # | Angriff | Abwehr | Pflichttest |
|---|---|---|---|
| T1 | Ausbruch zum Host oder in die Runtime: Host-Dateien, Runtime-Socket, `/proc` des Hosts | Rootless Container, Read-only-Root, nur Volume und tmpfs beschreibbar, kein Runtime-Socket, eigene Namensräume | Container: Zugriffe scheitern; Runtime-Inspect zeigt genau die erwarteten Mounts |
| T2 | Rechteausweitung: setuid, Capabilities, root | `no-new-privileges`, keine Capabilities, kein root, Seccomp-Profil | Container: `NoNewPrivs=1`, `CapEff=0`, setuid-Versuch scheitert |
| T3 | Chat A liest, schreibt oder beendet Chat B (gleiche oder andere Person, andere Org) | Eigener Container und eigenes Volume je Chat, Zuordnung nur aus der Serverseite (Chat-ID nach Besitzprüfung) | Container und Integration: zwei Umgebungen gleichzeitig, keine gegenseitige Sicht; fremde Chat-ID im Aufruf ohne Wirkung |
| T4 | Netz ohne Freigabe: Keplura-Server, Datenbank, Startdienst, Host, Metadatenadresse, Internet, DNS | `network=none` | Container: jedes Ziel einzeln scheitert, auch DNS |
| T5 | Netz mit Paketquellen: anderes Ziel, IP-Literal, Weiterleitung, fehlende oder falsche SNI, internes Ziel hinter freigegebenem Namen | Relay aus TU-06f unverändert | Container: `pip install` über die Freigabe gelingt; R-Fälle aus TU-06f für die Terminal-Umgebung erneut grün |
| T6 | Befehlsinjektion in den Startdienst oder Agenten: Befehl verändert Image, Mounts, Netz, Grenzen oder Zielumgebung | Startauftrag enthält nur Umgebungs-ID und Befehl; die gesamte Container-Spezifikation stammt aus der Deklaration | Unit und Container: zusätzliche Felder und fremde IDs werden abgelehnt, null Starts |
| T7 | Zugangsdaten im Container: Bridge- oder Startdienst-Token, Datenbank, Provider-Schlüssel, Sitzungen | Container erhält keine Geheimnisse; Token des Startdiensts nur außerhalb | Container: Umgebung, Dateien und `/proc` enthalten keine Geheimnisse (synthetische Werte) |
| T8 | Ressourcen: Fork-Bombe, Speicherfresser, volle Platte, viele Umgebungen | Grenzen je Container, Kontingent je Volume, Obergrenzen je Org und insgesamt | Container: jede Grenze greift mit festem Fehler, eine Kontrollumgebung bleibt bedienbar |
| T9 | Prozesse oder Container überleben Leerlauf, Abschalten, Chat-Löschung oder einen Absturz des Startdiensts | Labels je Instanz, Org und Chat; Aufräumen bei Stopp, Löschung und Neustart | Container: alle Fälle einzeln, fremde Instanzen bleiben unberührt |
| T10 | Daten bleiben zu lange liegen | Löschung nach Frist, bei Chat-, Bereichs-, Personen- und Org-Löschung sowie Mitgliedschaftsentzug, auch nach Neustart; gestoppte Volumes zählen zum Speicherpool | Integration und Container: Volume nach jedem Auslöser weg |
| T11 | Pfad-Tricks bei Dateiwerkzeugen: `..`, Symlinks nach außen, Gerätedateien, übergroße Dateien | Auflösung im Container unterhalb `/home/user`, keine Symlinks nach außen, Größengrenzen | Unit und Container |
| T12 | Schädliche Exporte: SVG mit Skript, falscher Typ, übergroße Datei | Artefaktregeln aus TU-06, Prüfung nach Inhalt | Unit und Integration |
| T13 | Ausgabe enthält Anweisungen an das Modell | Ergebnis bleibt Werkzeugtext ohne Wirkung auf Freigaben | Integration: kein CRITICAL-Aufruf ohne Bestätigung |
| T14 | Inhalte aus Anhängen fließen über Ergebnisse in externe Werkzeuge | Ergebnis intern, TU-04c | Integration |
| T15 | Schalter aus, Werkzeugart abgewählt, Dienst nicht aktiviert | Werkzeug nicht angeboten; laufende Befehle abgebrochen, Container gestoppt | Integration |
| T16 | Manipuliertes oder nachgeladenes Image | Image per Digest, Prüfung beim Start | Unit und Container: anderer Digest startet nicht |
| T17 | Verspäteter Start, Upload oder Befehl stellt gelöschte Daten wieder her | Dauerhafte Löschaufträge, Grabsteine und Generationsprüfung im Startdienst, Altersgrenze für Nachrichten | Integration und Container: aufgehaltene Nachricht nach Löschung ohne Wirkung |

## Non-Goals

- keine Oberfläche mit Dateibrowser, interaktivem Terminal oder Webvorschau (das ist TU-07e3);
- keine Umgebung je Person oder über Chats hinweg, keine Freigabe von Umgebungen an andere;
- kein Netz außer den im Deployment freigegebenen Paketquellen, keine Freigabe über die Admin-Oberfläche;
- kein Zugriff auf Wissensdokumente oder andere Chats aus der Umgebung;
- keine Ausführung im Keplura-Serverprozess, kein Docker-Socket im Container, kein Kubernetes;
- keine Server-Vorschau gestarteter Webdienste.

## Acceptance Criteria

1. Die Abwägung zur Bauweise und der Testplan sind vor dem Hauptteil von der unabhängigen Prüfung bewertet.
2. T1–T17 haben grüne Tests, die ohne die Abwehr rot wären. Die Container-Tests laufen im echten rootless Podman; ihr Nachweis liegt unter `ci/evidence/`.
3. Die Migration ist additiv.
4. Imageinhalt, Größe, Digest, Standardgrenzen und die Deklaration der Paketquellen sind im PR und in `docs/development.md` bzw. dem Deployment-Handbuch dokumentiert.
5. Das Deployment-Handbuch nennt das Restrisiko bei freigegebenen Paketquellen.
6. Einmal lokale Linux-CI am Ende als Nicht-root mit acl. Unabhängiges Code- und Security-Review gemäß AGENTS.md.

## Workspace

Eigener Worktree auf Branch `feat/tool-use-tu07e2` ab main. Draft-PR, Merge nach PO-Freigabe.

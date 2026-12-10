# Keplura — PROJECT STATE (autoritative, knappe Projekt-Wahrheit)

**Aktuelle Arbeitspriorität 03.12.2026 — Tool Use:** TU-01 bis TU-06 sowie TU-07a, b, d und e1 sind abgeschlossen und auf main (TU-05a: PR #36; TU-05b–d: PR #37; TU-06: PR #39; TU-06c: PR #43; TU-06f: PR #46; TU-07a/b/d: PR #49; TU-07e1: PR #52, Squash-Merge 82a178f). TU-07e2 Phase 1 (Bauweise und Testplan, [Entwurf](tasks/TU-07e2-design.md)) ist nach zwei Prüfrunden freigegeben und auf main (PR #55, Squash-Merge a82336e). Die Voraussetzung PR #57 ist auf main: Werkzeugdaten (Karten, Artefakte, Code-Ergebnisse, Fragezustand) werden mit Chat, Bereich und Org in derselben Transaktion gelöscht. Aktive Aufgabe: [TU-07e2](tasks/TU-07e2-open-terminal.md) Phase 2 auf Branch `claude/brave-newton-btphuj` (Stand 10.12.2026, noch ohne PR): Image und Startdienst, Werkzeuge im Chat mit Org-Schalter, dauerhafte Löschaufträge und Abgleich, `write_file`-Inhalte getrennt von der Karte, Exporte bis 10 MiB, Anhänge in `uploads`, Einstellungen für Werkzeugrunden mit Terminal. Unabhängiges Code- und Security-Review mit einer Nachprüfung: freigegeben mit Anmerkungen; die hier testbaren Folgebefunde sind behoben (Frist auf dem Server, Org-Stopp-Grenze, Übertragungsbudget im Dienst, Sperre beim Platzschaffen, Exportbudget bis zur Speicherung, Keep-alive während Terminal-Aufrufen). Paketquellen über das Relay (T5) sind umgesetzt (optional per `terminal.json`, Relay aus TU-06f unverändert). Offen in Phase 2: der Nachweis der Container-Tests im echten rootless Podman (T1, T2, T4, T5, T8, T9, Teile von T10/T16/T17); danach ein abschließender lokaler CI-Lauf und Review der Änderungen seit der Freigabe (Klasse A, inkl. T5). Danach TU-07e3 (Oberfläche, u. a. Kartenvorschau und Nachladen des vollständigen `write_file`-Inhalts). PO-Hinweis: Office-Dateien (docx/xlsx/pptx) aus `export_file` weisen die TU-06-Artefaktregeln heute ab; ob sie zugelassen werden, ist eine PO-Entscheidung. Folgeaufgaben aus den Reviews zu #57 (nicht blockierend): mengenbasiertes Löschen je Bereich und Index `tool_execution_guard(conversation_id)`; Aufräumen verwaister Werkzeugzeilen nach Wettlauf mit einer Löschung sowie Altbestände früherer Bereichs- und Org-Löschungen (eine löschende Migration wäre Klasse A). Offen vor Beta: Sonderbereiche wie `2001:db8::/32` gelten in `SsrfGuard.publicRouteAllowed` als öffentlich (Befund aus #46, im Relay behoben); der Fix geht mit dem nächsten PR, der die SSRF-Regel berührt (PO 30.11.2026: „mach a“). Rollen: Implementierung und unabhängige Prüfung (Code + Security) getrennt. Verbindlich bleiben TOOL_USE_PLAN.md, die Herkunftsprüfung vom 22.11.2026, genau eine aktive Implementierung und alle Sicherheits-/Merge-Gates. Kein Release/Deployment.

**Stand 03.12.2026 — TU-07e1 abgeschlossen (PR #52):** Squash-Merge 82a178f auf main (PO im Chat am 03.12.2026: „Kleinigkeiten fixen, mergen“); nach Fetch Baumvergleich gegen den Head 039aeb6 identisch, Feature-Branch und Worktree entfernt. Spec mit PR #51 (1be0322). Umfang: eingebautes Werkzeug `execute_code` (Art `code`, READ, ohne Einzelbestätigung, internes Ergebnis nach TU-04c), nur bei Org-Schalter `codeInterpreterEnabled` (nur OWNER, auditiert); Python läuft nur in der App in gepinntem, lokal gebündeltem Pyodide 314.0.8 (Python 3.14.2) in einem Sandbox-iframe mit strenger CSP und Worker ohne Netz; Ergebnis über einmalige, an Person/Org/Chat/Karte/Sitzung gebundene Ausführungs-ID mit CSRF, 30-s-Grenze, Ausgaben begrenzt, bis zu 4 Bilder; V43 additiv; Installer +53 MB. Prüfung: Runde 1 auf a4b950e REQUEST CHANGES (Code: 1 major – Code verschwand von späteren Karten, 4 minor; Security: 1 medium – Netzsperre im Worker umgehbar, 3 low), korrigiert in 06c56bc..279a697 (u. a. IIFE, fail-closed CSP-Selbsttest, weitere Sperren); Re-Review Code und Security APPROVED WITH COMMENTS auf 279a697; danach Minor/Low in 039aeb6 behoben (Freigabe-Rennen der Sandbox, connect-src-Probe), nur gezielte Tests (code_sandbox_e2e 20/20 in Chromium, vue-tsc). Lokale Linux-CI Exit 0 auf Produktcommit 279a697 (Nicht-root, acl, Docker Desktop; 1155 Server-Tests, 0 Fehler, 8 übersprungen; desktop:code-sandbox 17/17) unter ci/evidence/20261203-181854/. Nicht geprüft: WebKitGTK/WKWebView (vor Beta: Sandbox-e2e dort laufen lassen), V43 auf PostgreSQL in voller Kette, Docker-Image-Build, kompletter Chat-Ablauf in der App. Folgeaufgaben (nicht blockierend): App-CSP (`csp: null`), Aufräumen liegengebliebener `code_execution`-Ergebnisse, Codewartezeit an Restbudget der Runde koppeln, Hinweis bei verworfenen Bildern > 2 MB, C1-/Bidi-Zeichen filtern, Lizenzinventar für das Pyodide-Bündel, Spec-Hinweis P7 (Code mit internem Inhalt bleibt auf der Karte).

**Stand 02.12.2026 — TU-07a, b, d abgeschlossen (PR #49):** Squash-Merge 799b8b9 auf main (Merge vom PO im Chat am 02.12.2026 beauftragt: „Ja, mergen“); nach Fetch Baumvergleich gegen den freigegebenen Head cbd82bc identisch, Feature-Branch und Worktree entfernt. Umfang: `chat_search`/`chat_read` über eigene frühere Chats der Org und `time_now`/`time_calculate` (Schalter `chatToolsEnabled`, V40); persönliches Gedächtnis je Person und Org, Ändern nur mit Bestätigung (Schalter `memoryEnabled`, V41); Aufgabenliste je Chat (V42); neue Werkzeugarten auch als Modellvorgaben wählbar. Prüfung: Review-Runde 1 auf e24a3cf REQUEST CHANGES (1 major: Gedächtniskarten nach Löschen unlesbar; 6 minor), alles korrigiert; Re-Review APPROVED WITH COMMENTS auf cbd82bc. Lokale Linux-CI Exit 0 auf Produktcommit 3a1b0ad (Nicht-root, acl; 1136 Server-Tests, 0 Fehler, 8 übersprungen) unter ci/evidence/20261202-194211/. Folgeaufgaben (nicht blockierend): Kennzeichen „keine Daten nach außen“ für Zeitwerkzeuge (F8), lesbarer Text statt Referenzen nach bestätigten Gedächtnisänderungen, gemeinsamer Transaktionsmanager, Größenzählung in `chat_read` per Abfrage.

**Stand 30.11.2026 — TU-06f abgeschlossen (PR #46):** Squash-Merge 448ac74 auf main (Merge vom PO im Chat am 30.11.2026 beauftragt: „ja mergen“); nach Fetch Baumvergleich gegen den freigegebenen Head 2f40213 identisch, Feature-Branch und Worktree entfernt. Umfang: stdio-Worker mit Freigaben (`egress` in `workers.json`, exakte Hosts und Ports) laufen je Sitzung in einem Pod mit Loopback-only-Netz neben einem festen Weiterleiter; das Relay im Startdienst prüft jedes `CONNECT` gegen die Freigabe, löst selbst auf, akzeptiert nur global routbare Adressen, prüft die TLS-SNI vor dem ersten Byte und verbindet nur zur geprüften Adresse; Grenzen je Sitzung, Protokoll ohne Nutzdaten. Worker ohne Freigabe unverändert. Prüfung: Code-/Security-Review auf 80ced39 mit 1 Major (Sonderadressen wie `2001:db8::/32`) und 2 Minor, behoben in bff2b06; Nachprüfung bestanden, keine offenen Befunde. Container-Abnahme R1–R17 auf bff2b06 und erneute TU-06c-Abnahme B1–B19 auf 80ced39 (ci/evidence/20261130-tu06f-container/, Podman 4.9.3 rootless unter WSL2), echter Server `mcp-server-fetch` 2025.4.7 über das Relay. Lokale Linux-CI auf bff2b06 Exit 0 (ci/evidence/20261130-184859/, Nicht-root mit acl): 1106 Server-Tests, 0 Fehler, 7 übersprungen. Offen: dieselbe Lücke in `SsrfGuard.publicRouteAllowed` für die übrigen Nutzer (vor Beta, mit dem nächsten SSRF-PR); Container-Abnahmen vor Beta auf dem Zielhost wiederholen; Restrisiken Domain Fronting und Abfluss an freigegebene Ziele wie vom PO am 29.11.2026 akzeptiert. Kein Release/Deployment.

**Stand 29.11.2026 — TU-06c abgeschlossen (PR #43):** Squash-Merge 6d5ba41 auf main (Merge vom PO im Chat am 29.11.2026 beauftragt: „Ja, mergen“); nach Fetch Baumvergleich gegen den freigegebenen Head b187bb2 identisch, Feature-Branch entfernt. Umfang: stdio-MCP-Server laufen je Sitzung in einem eigenen netzlosen Container (rootless Podman, cgroup v2, Seccomp ohne `socket`, feste Limits) hinter einer HTTPS-Bridge mit sitzungsgebundenem Besitznachweis; Startdienst über Unix-Socket, Aufräumen eigener Worker nach Absturz; Migration V39. Prüfung: Vorabprüfung des Entwurfs, Code-/Security-Review auf 2360063 ohne Blocker/Major; fehlende Container-Abnahme nachgeholt. Container-Abnahme B1–B19 bestanden (ci/evidence/20261129-tu06c-container/, Podman 4.9.3 rootless unter WSL2), inklusive `server-filesystem` 2.4.1 mit aktivem Seccomp-Profil; dabei behoben: Worker blieb nach Ausgabeüberlauf in `stopping` (`podman rm --time=0`). Nachprüfung auf 6f193f0 APPROVE; Minor (doppelt kodierte Umlaute in zwei Doku-Dateien) nach Freigabe in b187bb2 behoben. Lokale Linux-CI auf 904076d Exit 0 (ci/evidence/20261129-151547/, Nicht-root mit acl): 1076 Server-Tests, 0 Fehler, 7 übersprungen; Rechte-Leser, Desktop-Build und cargo check grün. Offen: Worker ohne Netz, Relay (B5) folgt als eigene Klasse-A-Aufgabe; Container-Abnahme vor Beta auf dem Zielhost wiederholen; Mindestversion von Podman nicht dokumentiert (getestet 4.9.3); MCP-HTTP-Client ohne IP-Bindung; kein echter OAuth-Anbieter getestet. Kein Release/Deployment.

**Stand 28.11.2026 — TU-06 abgeschlossen (PR #39):** Squash-Merge 9364c77c938b5e39b4b1d86f49a51831f3274b73 auf main (Merge vom PO im Chat am 28.11.2026 beauftragt: „Ja, mergen“); nach Fetch Baumvergleich gegen den freigegebenen Head a256554 identisch, Feature-Branch und Worktree entfernt. Umfang: TU-06a OpenAPI-Adapter, TU-06b persönliche OAuth-Verbindungen (Anmeldung im App-Fenster wie OIDC-Login, Einmal-Code nur für die startende Sitzung, Rückkehradresse je Flow, HTTPS-Pflicht, IP-gebundene Token- und OpenAPI-Anfragen), TU-06d Bild- und Dateiergebnisse; Migrationen V35–V38. TU-06c (stdio-Bridge) wurde auf PO-Entscheidung zurückgenommen und folgt als eigene Aufgabe. Prüfung: Review-Runde 1 REQUEST CHANGES (1 Blocker, 7 Major, 1 Minor), Korrekturen, Nachprüfung unabhängiges Review APPROVE mit einem Minor (desktop-Query-Parameter), behoben in 96567ab. Lokale Linux-CI auf 96567ab Exit 0 (ci/evidence/20261127-212336/, Nicht-root mit acl): 1065 Server-Tests, 0 Fehler, 6 übersprungen; Rechte-Leser, Desktop-Build und cargo check grün. Offen: kein echter OAuth-Anbieter getestet; MCP-HTTP-Client ohne IP-Bindung (Folgeaufgabe); Anbieter, die eingebettete App-Fenster verweigern; nur eine Desktop-Rückkehradresse je Deployment. Kein Release/Deployment.

**Stand 26.11.2026 — TU-06 implementiert, Prüfung offen, nicht gemergt:** Ein Draft-PR auf Branch `feat/tool-use-tu06` mit einem Commit je Teilschritt. TU-06a OpenAPI-Adapter (c7566ab): Admin-Server mit fester Basis-URL, OpenAPI 3.0/3.1 nur JSON ≤ 1 MB, nur lokale `$ref`, Werkzeuge nur aus Operationen mit `operationId`, Pfad/Query/JSON-Body, SSRF-Prüfung, keine Weiterleitungen; Tabellen V35. TU-06b persönliche OAuth-Verbindungen (08dfa73): Authorization Code + PKCE S256 für MCP-HTTP- und OpenAPI-Server, Tokens je Person/Org/Server verschlüsselt, Erneuerung durch den Server, ohne eigene Verbindung kein Angebot, Trennen und Admin-Änderungen wirken sofort; Tabellen V36. TU-06c isolierte stdio-Bridge (19d01fa): Modus `--mcp-stdio-bridge` im eigenen, standardmäßig deaktivierten Compose-Dienst `mcp-bridge`, Deklaration nur in `deploy/mcp-bridge/servers.json`, Anbindung über den vorhandenen MCP-HTTP-Adapter, Bridge-Einträge standardmäßig internes Ziel (V37); Abweichung: je MCP-Sitzung ein frischer Prozess. TU-06d Bild- und Dateiergebnisse (37ea701): Artefakte nach Magic Bytes (PNG/JPEG/WebP/GIF/PDF/CSV/Text/JSON), Grenzen 4 je Aufruf, 5 MB, 10 MB je Frage, 40 MP, eigene Tabelle (V38), Download mit Eigentümerprüfung und festen Headern, Modell nur Platzhalter. Keine neue Laufzeitabhängigkeit. Implementierung und unabhängige Prüfung (Code + Security) durch getrennte Agenten, Prüfung noch offen. Vollständige lokale Linux-CI auf dem finalen Produktstand 37ea701 Exit 0 (ci/evidence/20261126-205059/, Nicht-root uid 1500 mit acl, sauberer Klon in der Cloud-Umgebung): 100 Klassen, 1053 Server-Tests, 0 Fehler, 6 übersprungen; Rechte-Helfer, Desktop-Build und cargo check grün; E2E nicht ausgewählt. Der erste Lauf (ci/evidence/20261126-204758/) scheiterte an einer Umgebungsursache, nicht am Produkt: ohne UTF-8-Locale konnte die JVM den Dateinamen „Kündigung Meier.md“ in ExposureScanServiceTest nicht anlegen; danach LANG=C.UTF-8 gesetzt. Zusätzlich liefen AttachmentPostgresProbeTest und ToolArtifactPostgresProbeTest gegen ein lokales PostgreSQL 16 mit pgvector grün (alle Migrationen bis V38). Offene Punkte: ~~Tauri-App öffnet den Systembrowser nicht~~ (überholt: Anmeldung im App-Fenster wie OIDC-Login, PO 27.11.2026); Keplura kennt keine Kontodeaktivierung (Austritt/Entfernen aus der Org löscht Verbindungen); kein echter Autorisierungsserver und kein Compose-Start der Bridge getestet. Nachtrag 27.11.2026: Bridge aus dem gebauten Jar als Nicht-root mit echtem stdio-Server `@modelcontextprotocol/server-filesystem` geprüft (Token-Pflicht, Protokollversion 2025-06-18, geleerte Kindumgebung, Prozessende nach DELETE, Start als root verweigert; ci/evidence/20261127-bridge-smoke/); `contracts/openapi.yaml` um die TU-06-Endpunkte ergänzt. **Nachtrag 27.11.2026, Prüfrunde 1: REQUEST CHANGES** mit 1 Blocker, 7 Major, 1 Minor. PO-Entscheidungen: OAuth-Anmeldung wie OIDC-Login im App-Fenster mit Einmal-Code (Blocker 1), TU-06c aus #39 herausnehmen (Major 8). Befunde 1–7 und 9 behoben mit Regressionstests (Tabelle in der TU-06-Spec), TU-06c zurückgenommen (b1206e0), Artefakt-Migration V38 → V37. Nachprüfung offen. Kein Release/Deployment.

**Stand 26.11.2026 — TU-05b–d abgeschlossen (PR #37), TU-05 damit vollständig:** Ein PR mit getrennten Commits je Teilschritt (PO-Entscheidung 25.11.2026, „ja opption 1“; Regel in TOOL_USE_PLAN.md und AGENTS.md verankert). TU-05b Modellvorgaben (f1377d4): ai_model.tool_use AUTO/OFF und tool_defaults_json (Werkzeugarten knowledge/attachments/web/mcp/ask), Admin-API PUT /api/v1/admin/models/{id}/tools, Admin-UI und Hinweise im Werkzeugmenü; OFF blockiert auch geplante Aufrufe; Migration V33 (zwei Spalten, keine Datenänderung, bewusst ohne CHECK-Regel). TU-05c Tool-Suche (48126c5): über 12 zulässigen Werkzeugen zuerst nur tool_search, höchstens 8 Freischaltungen je Suche und 32 insgesamt, nur im versiegelten Fragekatalog, gespeichert in tool_question.visible_tools_json (V34) und in Fortsetzungen wiederhergestellt; die stille Kürzung auf 32 entfällt. TU-05d Rückfragen (1f76215): eingebautes READ-Werkzeug ask_user, Rückfragekarte mit Optionen/Freitext, serverseitige Antwortprüfung vor dem Verbrauch, genau eine Fortsetzung, danach höchstens eine bestätigungspflichtige Folgeaktion; nie allein angeboten. Implementierung und unabhängige Prüfung (Code + Security) durch getrennte Agenten, Prüfung noch offen. Vollständige lokale Linux-CI auf a943eabc53c7e0f8f491f8e39960110e86d24f49 Exit 0 (ci/evidence/20261126-190510/, uid 1500 mit acl 2.3.2, sauberer Klon im Image keplura-ci:local): 95 Klassen, 1014 Server-Tests, 0 Fehler, 5 übersprungen; Rechte-Helfer, Desktop-Build und cargo check grün. Prüfrunde 1: zwei Major-Befunde (1: Schreibaktion trotz offener Rückfrage im selben Modellpaket, auch Security medium; 2: nach einer reinen Suchrunde gefundene WRITE-/CRITICAL-Werkzeuge blockiert). Behoben in a06de0e mit Regressionstests (ohne Fix rot, mit Fix grün). Neue vollständige lokale Linux-CI auf a06de0e4dd381a849d494213fa244b52da2c59f9 Exit 0 (ci/evidence/20261126-191829/, uid 1500 mit acl 2.3.2): 95 Klassen, 1017 Server-Tests, 0 Fehler, 5 übersprungen; Rechte-Helfer, Desktop-Build und cargo check grün. Unabhängiges Review: APPROVED (Code + Security) auf 94ebf13, beide Major-Befunde behoben, keine neuen blockierenden Befunde; das Review hat 16 gezielte Tests selbst ausgeführt, inklusive der zwei ursprünglich fehlgeschlagenen Regressionstests. Danach nur Evidence und Dokumentation. Merge vom PO im Chat am 26.11.2026 beauftragt („Ja, mergen“), Squash-Merge ohne Co-Author-Zeilen. Kein echter Modelllauf, keine Browser-/Feldtests. Kein Release/Deployment.

**Stand 25.11.2026 — TU-05a abgeschlossen (PR #36):** Werkzeugauswahl je Chat: Serverstandard, Teilauswahl freigegebener Werkzeuge über stabile IDs oder explizit leer; Migration V32 (zwei Spalten, keine Datenänderung). Implementierung durch einen Agenten. Erste unabhängige Prüfung durch separaten Agenten auf b0b9fcc freigegeben. Unabhängiges Review: APPROVED (Code + Security) auf 7bfad55 (Produktcode identisch mit ee30703), keine blocker/major/high/medium. Selbst ausgeführt: 136 gezielte Tests grün (ChatApiIntegrationTest, ToolConfirmationTest, ToolExecutionServiceTest, WebSearchToolTest, FlywayBaselineMigrationTest; PostgreSQL-Probe nicht lokal). Info, nicht blockierend: Öffnen des Werkzeugmenüs in einem neuen Chat legt den Chat an; entfernte Werkzeuge fallen still aus der Auswahl; beschädigte gespeicherte Auswahl führt zu Serverfehler statt Standard. Vollständige lokale Linux-CI auf ee3070344a79431b87f97137297c7da355b8a7cb Exit 0 (ci/evidence/20261125-195230/, uid 1500 mit acl 2.3.2): 92 Klassen, 997 Tests, 0 Fehler, 5 übersprungen. Danach nur Evidence und Dokumentation. Merge vom PO im Chat am 25.11.2026 beauftragt („Ja, mergen“), Squash-Merge ohne Co-Author-Zeilen. Kein Release/Deployment.

**Stand 25.11.2026 — TU-04e abgeschlossen auf main (PR #34):** Das Review fordert auf 71f27e6 Änderungen (PR #34, Kommentar 7171970083): medium eingebettete IPv4-Routen, minor SOCKS-Pfad und zusätzliche reservierte IPv4-Bereiche; HTTPS → HTTP nur info. Produktkorrektur 8387fc35f894205bd65370b462586fe733cd7e12 gepusht: öffentliche Route-Policy auch auf IPv4-Ziele in ::/96, ::ffff:0:0/96, 64:ff9b::/96 und 2002::/16; lokales 64:ff9b:1::/48 mangels eindeutiger netzspezifischer Abbildung vollständig gesperrt. Socket nutzt Proxy.NO_PROXY; 0/8, 240/4 und 198.18/15 ebenfalls gesperrt. Gezielte Tests 116/116 grün (Literal und DNS mit Verbindungszähler, SOCKS-Regression, öffentliche Gegenbeispiele). Neue vollständige lokale Linux-CI auf Produktstand 8387fc35f894205bd65370b462586fe733cd7e12 Exit 0 (ci/evidence/20261125-191631/, uid 1500 mit acl 2.3.2): 92 Klassen, 990 Tests, 0 Fehler, 4 übersprungen; Rechte-Helfer, Desktop-Build und cargo check grün. Nach dem Lauf nur Dokumentation und Evidence. Unabhängiges Review: APPROVED (Code + Security) auf 8387fc3; der PO hat die Freigabe im Chat am 25.11.2026 übermittelt und den Merge ausdrücklich beauftragt. Keine offenen Blocker/Major-Befunde. Nach dem freigegebenen Produktstand nur Dokumentation und Evidence; kein erneuter CI-Lauf nach Lean verification. PR #34 als Squash-Merge 36014cae02fccfc953dde4b27b6de1fd43b6d4e0 übernommen; nach Fetch auf main verifiziert, vollständiger Dateibaum identisch mit freigegebenem PR-Head 12c2151. Autor Marcello (marcello-conocchia), keine Co-Author-Zeilen. Damit TU-04 vollständig abgeschlossen. Nächste Aufgabe TU-05a ist spezifiziert, nicht gestartet. Kein Release/Deployment.

**Historischer Prüfstand vor dem Review (25.11.2026) — TU-04e in Draft-PR #34, noch nicht auf main:** web_fetch lädt öffentliche HTML-/XHTML-/Textseiten über den bestehenden Web-Adapter und dieselben drei Freigaben wie TU-04d. Eigener IP-gepinnter HTTP-Abrufer, TLS mit Originalhostname, jede DNS-Antwort und Weiterleitung geprüft, keine Admin-CIDR-Ausnahmen; drei Weiterleitungen, 10 s insgesamt, 2 MB Körper, begrenzte Header, Ergebnis höchstens 8 000 Zeichen. Bestehendes jsoup, keine neue Abhängigkeit oder Migration. Implementierung durch einen Agenten; separater nicht schreibender Agent: Code APPROVED WITH COMMENTS und Security APPROVED auf 325ae46, keine blocker/major/high/medium. Beide Minor-Hinweise (langer Titel, HTTP-Charset für HTML) in d64ec60 mit Regressionen behoben, Freigabe bleibt nach Review-rounds-Regel gültig. Einmal lokale Linux-CI als uid 1500 mit acl 2.3.2 auf Produktstand d64ec6056b89fefb3bf28f1f9604c6903b8077d2 vollständig Exit 0: 92 Klassen, 936 Tests, 0 Fehler, 4 übersprungen; Rechte-Helfer, Desktop-Build und cargo check grün. Evidence ci/evidence/20261125-185440/ (MATRIX.md + ci-local.log). Nach dem grünen Lauf nur Dokumentation und Evidence. Gezählte lokale HTTP-/HTTPS-Fixtures und geskriptetes Gateway; kein echter Modell-/Internetlauf, keine Browser-/Feldtests. Entwickler mergt nicht selbst. TU-04 bleibt bis zur Übernahme offen; danach TU-05. Kein Release/Deployment.

**PO-Rollentausch 21.11.2026 (Chat):** Ein Agent übernimmt für TU-03a, TU-03b, TU-03c, TU-04a und TU-04b die Implementierung und ein anderer Agent das unabhängige Code-/Security-Review. Für TU-04c und TU-04d wieder umgekehrt (PO 23./24.11.2026). Kein Selbst-Approve oder Merge durch den Entwickler.

**Stand 24.11.2026 — TU-04d abgeschlossen:** PR #32 als Squash-Merge ddc05a9348ff812fd5a6c1275449aca870896906 auf main übernommen (PO-Auftrag im Chat); nach Fetch Baumvergleich gegen freigegebenen Head 2fffa59 identisch. Eingebautes externes READ-Werkzeug web_search (Adapter web) über den unveränderten WebSearchService (Anbieter, gesperrte Domains, Trefferzahl, SsrfGuard). Angeboten nur bei eingerichtetem Anbieter, eingeschaltetem neuem Org-Schalter „Websuche als Werkzeug“ (OWNER, Audit, eigene web_revision, standardmäßig aus; Migration V31 additiv) und „Im Web suchen“ in der Frage; Fortsetzungen bleiben an den Originalkatalog gebunden. Die unveränderte Vorabsuche fragt den Anbieter weiterhin ohne Org-Schalter. Treffer sind externe Quellen ([W1] Titel/Link/Auszug, Steuerzeichen normalisiert); nach internen Inhalten wird eine Suchanfrage ohne wörtliche Herkunft zur Bestätigungskarte mit privaten Argumenten (TU-04c). Ausführung an den geprüften Anbieter-Snapshot gebunden (Fingerprint ohne API-Schlüssel), Anfragen über 400 UTF-16-Einheiten abgelehnt, Anbieterfehler als fester Text. PO-Zuweisung 24.11.2026: Implementierung und unabhängige Prüfung durch getrennte Agenten. Runde 1 auf 83eb637: major/medium Anbieterwechsel nach dem Recheck, minor Unicode-Kürzung, info Vorabsuche; Korrektur f0fd6c4; Nachprüfung: Code-/Security-Freigabe auf 2fffa59 ohne neuen Befund. Lokale Linux-CI Exit 0 auf f0fd6c4 (uid=1500(ci), setfacl 2.3.2): 91 Klassen, 892 Tests, 0 Fehler, 4 übersprungen; Evidence ci/evidence/20261124-185135/. PostgreSQL 16: V1–V31 und PG-Probe 3/3 grün. GitHub Actions nicht bindend. Keine Browser-QA (nicht beauftragt), kein echter Anbieter-, Modell-, Release- oder Deploymentnachweis. Bekannte Grenzen: Abschalten während eines bereits anlaufenden Aufrufs holt diesen nicht zurück (info aus der Prüfung); API-Schlüsselwechsel beim selben Ziel bindet offene Karten nicht neu; Treffer können weitere Lese-Suchen anregen, nie Schreibrechte. Weiter offen: Aufbewahrung tool_question, 5 Dependabot-Warnungen auf main.

**Stand 23.11.2026 — TU-04c abgeschlossen:** PR #30 als Squash-Merge 35fa2d24c84bf06e9b412c4b9d89e23f24193503 auf main übernommen (PO-Auftrag im Chat); nach Fetch Baumvergleich gegen freigegebenen Head 3d3a2fb identisch. Eingebauter Adapter attachments mit den READ-Werkzeugen attachment_list, attachment_search (wörtlich, ohne Groß-/Kleinschreibung, höchstens 8 Treffer) und attachment_read (höchstens 4 000 Zeichen ab Position), auch hinter dem 40 000-Zeichen-Budget der Abschlussantwort; gleicher Org-Schalter wie die Wissenswerkzeuge, angeboten nur bei vorhandenen Anhängen. Nur Anhänge des eigenen Chats (Person/Org/Bereich/Chat, created_by), fremde oder geratene IDs ohne Inhaltszugriff; nur Fundstellen gespeichert, Text neu aufgelöst, Löschen eines Anhangs bricht offene Karten nach dem Commit ab. Aus der Prüfung: private Folgeargumente (Werte ohne wörtliche Herkunft nach internen Inhalten) werden markiert (Migration V30, additiv, tool_call.private_arguments) und im selben UPDATE wie der Statuswechsel gelöscht, sobald die Karte nicht mehr ausführbar ist; dauerhafte Bereinigung beim Start, minütlich und vor jeder Kartenansicht (abgelaufene Vorschläge, hängende RUNNING-READ-Karten nach 5 Minuten; Status bleibt unklar, nichts wird erneut ausgeführt). Ausgeführte bestätigte WRITE/CRITICAL-Aktionen behalten ihre Argumente als Aktionsnachweis (im Review als vertretbar bewertet). Unbekannte Modellschlüssel erscheinen in Fehlern nur als fester Platzhalter. Sichtbare Folge: Argumente aus internen Treffern (auch document_read) werden auf Karten nicht mehr als Argumenttext angezeigt. PO-Zuweisung 23.11.2026: Implementierung und unabhängige Prüfung durch getrennte Agenten. Runde 1 auf 53e75d1: zwei major/medium (private Folgeargumente, Feldnamen); Nachprüfung auf 89ba1a0: ein neuer major in der Korrektur (nicht atomar, RUNNING ausgenommen); zweite Nachprüfung: Code-/Security-Freigabe auf 3d3a2fb ohne Befund. Lokale Linux-CI Exit 0 auf b973a0e (uid=1500(ci), setfacl 2.3.2): 90 Klassen, 879 Tests, 0 Fehler, 4 übersprungen; Evidence ci/evidence/20261123-175718/. PostgreSQL 16: V1–V30 und PG-Probe 3/3 grün (Folgepunkt aus #28 erledigt: Kartenabbruch beim Transkriptlesen auf PostgreSQL geprüft). GitHub Actions nicht bindend, nur die bekannten 4 Datenquellen-ACL-Fälle rot. Keine Browser-QA (nicht beauftragt), kein echter Modell-, Release- oder Deploymentnachweis. Bekannte Grenzen: wörtliche Suche zeichenweise (z. B. „ß“ ≠ „SS“), Positionen als UTF-16-Indizes der NFC-Form, ein fehlgeschlagener Aufruf beendet die weiteren Werkzeugaufrufe der Runde. Weiter offen: Aufbewahrung tool_question, 5 Dependabot-Warnungen auf main.

**Stand 22.11.2026 — TU-04b abgeschlossen:** PR #28 als Squash-Merge 8e88e8d1c6fead99a5f27864d5a2dc573a57a70c auf main übernommen (PO-Auftrag im Chat); nach Fetch Baumvergleich gegen freigegebenen Head 909ede8 identisch. Eingebautes READ-Werkzeug document_read im Wissens-Adapter (gleicher Org-Schalter): liest bis zu 3 Abschnitte vor und nach einem knowledge_search-Treffer derselben Frage (höchstens 7 Abschnitte / 8 000 Zeichen) und zitiert sie. Anker nur aus eigenen erfolgreichen Suchkarten der Frage mit aktuellem Suchhash; KB aus der gespeicherten Fundstelle, muss weiter zum Chat gehören; geratene IDs, andere Fragen oder gelesene Nachbarn schaffen keine Anker und fragen die Dokumentablage nicht ab. Volle ACL-Kette, nur Fundstellen gespeichert, Herkunftsmarkierung wie TU-04a. Folgepunkt aus #26 behoben: offene Karten nur bei nachgewiesenem Entzug oder Definitionsänderung beim Lesen abgebrochen, bei vorübergehenden Fehlern offen mit ausgeblendeten Werten und gesperrter Ausführung; kurzer Lese-Cache je Vorgang. Implementierung und unabhängige Prüfung durch getrennte Agenten: Code-/Security-Freigabe auf 909ede8 ohne blocker/major/minor, zwei info. Lokale Linux-CI Exit 0 auf 8665d0d (uid=1500(ci), setfacl 2.3.2): 88 Klassen, 832 Tests, 0 Fehler, 1 übersprungen; Evidence ci/evidence/20261122-195911/. GitHub Actions nicht bindend, nur die bekannten 4 Datenquellen-ACL-Fälle rot. Keine Migration, keine Browser-QA (nicht beauftragt), kein echter Modell-, Release- oder Deploymentnachweis. Info-Folgepunkte: Transkript ohne gemeinsame Lesetransaktion (PostgreSQL-Integrationsprobe für den Kartenabbruch beim Lesen offen; der read-only-Fehler aus #26 ist damit vermutlich behoben); Fehler-Cache je Lesevorgang bewusst fail-closed. Weiter offen: Aufbewahrung tool_question, 5 Dependabot-Warnungen auf main.

**Stand 22.11.2026 — TU-04a abgeschlossen:** PR #26 als Squash-Merge 841ae007aa35238e28a5a0a8d91f81eff5a2b386 auf main übernommen (PO-Auftrag im Chat); nach Fetch Baumvergleich gegen Head e191bf3 identisch. Eingebautes READ-Werkzeug knowledge_search, standardmäßig aus, Freigabe je Organisation durch OWNER; nur Wissensbasen des Chats über SearchService, höchstens 8 Treffer / 8 000 Zeichen, Zitate. Karten, Dialog und frühere Belege speichern nur Fundstellen; Auszüge werden mit aktuellen Rechten neu aufgelöst, Rechteentzug beendet die Runde, bricht offene Karten ab und entfernt Zitate. Herkunftsprüfung nach internen Treffern (Wissenssuche oder als intern markiertes MCP-Ziel): zusammenhängende Tokenfolge aus Frage oder einem externen Ergebnis, kanonische Schreibweise (NFC, einzelne U+0020, eine Unicode-Leerraumdefinition, auch für strukturierte Schemawerte), kurze Werte nur aus der Frage, höchstens 8 freie Werte je Aufruf; sonst Karte mit einmaliger Fortsetzung, ohne neue Schreibrechte. MCP-Ziel intern/extern je Organisation (Standard extern, Revision, Audit). Nicht endliche Zahlen vor Kanonisierung gesperrt (Befund aus #23). Migration V29 additiv. Reviews: unabhängige Prüfung der Implementierung (Runde 1 ohne Freigabe: major Zerlegung über Wortmenge, minor interne Ziele); Korrekturen auf PO-Auftrag durch den Prüfer, anschließend vom ursprünglichen Entwickler geprüft (major Unicode-Leerraum, dann Freigabe auf 483d1de mit einem minor zu strukturierten Schemawerten, in 599043d mit gezielter Regression behoben, ohne neue Runde gemäß Review rounds). Lokale Linux-CI Exit 0 auf b4fe684 (uid=1500(ci), setfacl 2.3.2): 87 Klassen, 796 Tests, 0 Fehler, 1 übersprungen; Evidence ci/evidence/20261122-184320/. GitHub Actions auf e191bf3 nicht bindend: 804 Tests, nur die bekannten 4 Datenquellen-ACL-Fälle rot. PostgreSQL 16: V1–V29 geprüft. Keine Browser-QA (nicht beauftragt), kein echter Modell-, Release- oder Deploymentnachweis. Ehrlicher Restkanal: Auswahl vorhandener zusammenhängender Folgen, Groß-/Kleinschreibung, boolesche Felder, Anzahl und Zeitpunkt der Aufrufe. Folgepunkte: view() bricht offene Karten auch bei vorübergehenden Lesefehlern ab und Fundstellen werden je Karte/Nachricht neu aufgelöst (in TU-04b aufgenommen); Aufbewahrung tool_question; 5 Dependabot-Warnungen auf main.

**Stand 22.11.2026 — TU-03c abgeschlossen, damit TU-03 abgeschlossen:** PR #23 als Squash-Merge 37362d7d39542bbb3f90cbb5e277c0e43fadf2ec auf main übernommen (PO-Auftrag im Chat); nach Fetch Baumvergleich gegen freigegebenen Head 74ec292 identisch. In der einmaligen Fortsetzung nach einer bestätigten, erfolgreichen CRITICAL-Aktion darf das Modell genau eine weitere WRITE/CRITICAL-Aktion aus dem ursprünglichen Katalog vorschlagen; sie wird nur als PENDING-Karte angelegt und braucht immer eine neue konkrete Bestätigung, auch bei WRITE. Bindung an die Elternkarte (Person/Org/Bereich/Chat/Frage, unveränderter Katalog und Definition), atomarer Einzelvorschlag, Duplikatsperre (Schlüsselreihenfolge und Zahlenschreibweise normalisiert), keine weitere Fortsetzung danach. Migration V28 additiv (tool_call.parent_call_id, tool_question.followup_used). Implementierung und unabhängige Prüfung durch getrennte Agenten: Code-/Security-Freigabe auf 74ec292 ohne Befund aus diesem PR; V1–V28 zusätzlich auf PostgreSQL 16 geprüft. Lokale Linux-CI Exit 0 auf 7e05e92 (Nicht-root ci mit acl): 85 Klassen, 729 Tests, 0 Fehler, 1 übersprungen; Evidence ci/evidence/20261122-105648/. Danach nur Nachweise/Dokumentation. GitHub Actions nicht bindend, nur die bekannten 4 Datenquellen-ACL-Fälle rot. Keine Browser-QA (nicht beauftragt), kein echter Modell-, Release- oder Deploymentnachweis. **TU-03 gesamt:** Suchen → Lesen → Nachsuchen → Antwort (TU-03a), einmalige Fortsetzung nach Bestätigung (TU-03b), eine bestätigungspflichtige Folgeaktion (TU-03c); gemeinsame Limits je Frage, Stop/neue Frage/Rechteentzug, keine Wiederholung. Bekannte Grenzen: höchstens eine Fortsetzung und eine Folgeaktion je Frage; manipulierte eigene Ergebnisse können READ-Argumente oder einen falschen Vorschlag beeinflussen (nie ohne Bestätigung schreibend). Vorbestehender Befund minor/low aus TU-02: nicht endliche Zahlen werden vor der Prüfung zu Text "Infinity" — in TU-04a aufgenommen. Weitere Folgepunkte: Aufbewahrung tool_question, 5 Dependabot-Warnungen auf main (3 mittel, 2 niedrig).

**Stand 22.11.2026 — TU-03b abgeschlossen:** PR #21 als Squash-Merge b1b9e72495c5fab0584a8d6ec89b0e3116845b38 auf main übernommen (PO-Auftrag im Chat); nach Fetch Baumvergleich gegen Head fe7a4d6 identisch. Nach Bestätigen/Ablehnen einer CRITICAL-Karte läuft dieselbe Frage genau einmal weiter: einmaliger 60-s-Fortsetzungsnachweis nur für die gewinnende Entscheidung (SHA-256, atomarer Claim), Restbudget der Frage in der DB (5 Modellanfragen, 8 Versuche, gemeinsame 120 s), READ-Versiegelung über die Runden-API im Dienst, Bindung an den ursprünglichen Katalog, Kontexttrennung wie TU-03a; die bestätigte Aktion wird nie erneut geplant oder ausgeführt. Externe Ausführungen einer Frage über DB-Guard serialisiert; Guard-Timeout/Interrupt vor Start beendet die Karte als BLOCKED. Migration V27 (tool_question, tool_execution_guard, nullable chat_message.prompt_message_id), additiv. Implementierung und unabhängige Prüfung durch getrennte Agenten: Code-/Security-Freigabe auf 31c1849 (kein blocker/major; ein minor, ein info), V27 zusätzlich auf PostgreSQL 16 geprüft. Lokale Linux-CI Exit 0 auf 88c8669 (Nicht-root ci mit acl): 85 Klassen, 701 Tests, 0 Fehler, 1 übersprungen; Evidence ci/evidence/20261121-205038/. Minor (Guard-Timeout ließ nie aufgerufene Karte auf RUNNING) in fe7a4d6 korrigiert, gemäß Review-rounds-Regel ohne neue volle CI oder Re-Review; gezielte Tests grün (ToolConfirmationTest 28, ChatToolLoopTest 39, ToolExecutionServiceTest 17). GitHub Actions auf fe7a4d6 als nicht bindende Zusatzinfo: 705 Tests, nur die bekannten 4 Datenquellen-ACL-Fälle der Actions-Umgebung rot. Keine Browser-QA (nicht beauftragt), kein echter Modell-, Release- oder Deploymentnachweis. Folgepunkt Aufbewahrung: tool_question hält Fragetext, eigene Werkzeugergebnisse und Webtreffer bis zur Chatlöschung; Leerung nach dem Fortsetzungsfenster in einer späteren Aufbewahrungsaufgabe.

**Stand 21.11.2026 — TU-03a abgeschlossen:** PR #19 als Squash-Merge 5c25bfa6cef8adc1318281a6ef2cbe3e44d5840e auf main übernommen (PO-Auftrag im Chat); nach Fetch Baumvergleich gegen freigegebenen Head e4f5555 identisch. Begrenzte Modell-/Werkzeugschleife: höchstens fünf Modellanfragen inkl. werkzeugloser Abschlussantwort, eine gemeinsame ToolTurn-Instanz je Frage (8 Versuche, 120 s, 16 000/8 000 Zeichen); nach Ergebnissen nur freigegebene READ-Folgeaufrufe, serverseitig gesperrt. Werkzeugfähige Anfragen sehen nur aktuelle Frage und eigene Schleifenergebnisse; Wissensbasis, Anhänge, Websuche, Verlauf und frühere bestätigte Ergebnisse nur in der Abschlussanfrage ohne Werkzeuge. Keine Wiederholung nach Fehlern, keine Wiederaufnahme nach CRITICAL-Bestätigung. Gestoppte gepufferte Antworten als abgebrochen gespeichert. Rollentausch zwischen Implementierung und Prüfung. Runde 1 auf ca14bc7 ohne Freigabe (major/medium READ-Datenabfluss über Belegkontext, zwei minor), korrigiert in 15e3b63; Code-/Security-Freigabe auf e4f5555. Lokale Linux-CI Exit 0 auf 15e3b63 (Nicht-root ci mit acl): 85 Klassen, 677 Tests, 0 Fehler, 1 übersprungen; Rechte-Helfer, Desktop-Build und cargo check grün. Evidence: ci/evidence/20261121-200201/. Danach nur Nachweise/Dokumentation. Keine Browser-QA (nicht beauftragt), kein echter Modell-, Release- oder Deploymentnachweis. GitHub-Actions-Job Server ubuntu rot wie schon bei #15/#17 (Datenquellen-ACL-Tests der Actions-Umgebung, nicht bindend). Bekannte Grenze: ein manipuliertes Werkzeugergebnis kann Argumente eines weiteren freigegebenen READ-Aufrufs derselben Schleife beeinflussen. Folgepunkte für TU-03b: READ-Versiegelung im Dienst statt beim Aufrufer; gleichzeitige Bestätigungen können das Zeitbudget gemeinsam überschreiten (aus TU-02).

**Stand 21.11.2026 — TU-02 abgeschlossen:** PR #17 als Squash-Merge 8f6852a40029c6c0e3ae8fa06b6edc437f24cb6b auf main übernommen; Fetch und vollständiger Baumvergleich gegen freigegebenen Head 01bf6f3 identisch. Aufrufkarten, einmalige konkrete CRITICAL-Bestätigung, verlustfreie Eingaben, Replayschutz, Generation/Stop-Markierung und gemeinsames Werkzeugzeitbudget. Drei major/medium-Befunde behoben; Code-/Security-Freigabe ausdrücklich auf 01bf6f3, Review-Threads geschlossen. Lokale Linux-CI Exit 0 auf Produktcommit 5b31a1a (Nicht-root mit acl): 84 Klassen, 655 Tests, 0 Fehler, 1 übersprungen; Rechte-Helfer, Desktop und Linux/Tauri grün. Evidence: ci/evidence/20261121-175832/. Danach nur Nachweise/Dokumentation. Gezielte Browser-QA vom PO berichtet: vollständige 23 Felder/große Ganzzahl, Argumenttext am MCP bytegleich, Doppelklick einmal, Replay 409, Ablehnen/neue Frage/Stop sperren alte/späte Karten. Grenzen: geskriptetes Gateway, eigener MCP-Server, H2, Deutsch/Dunkelmodus, keine mobile Abnahme; PostgreSQL-V26/Generation separat geprüft. Kein echter Modell-, Release- oder Deploymentnachweis. Nicht blockierende Folgepunkte: gleichzeitige Bestätigungen können das Zeitbudget gemeinsam überschreiten; Stop vor Speicherung einer Frage erfasst nur frühere Fragen. Vorbestehender Antwortstatus nach Stop im Werkzeug-Turn wird in TU-03a korrigiert; weder automatischer Aufruf noch Sicherheitsfreigabe daraus ableiten.

**Stand 21.11.2026 — TU-01 abgeschlossen:** PR #15 als Squash-Merge 1296cdb038cb419918645f15e37d62acccdbe585 nach main übernommen; nach Fetch vollständiger Baumvergleich mit freigegebenem Head b378109 identisch. Unabhängige Code-/Security-Freigabe ausdrücklich auf b378109, alle drei Befunde geschlossen. Lokale Linux-CI Exit 0 auf Produktcommit 7c33de9, Nicht-root mit acl; 83 Klassen, 629 Tests, 0 Fehler, 1 übersprungen; Rechte-Helfer, Desktop-Build und Linux-Tauri grün. Evidence: ci/evidence/20261121-104549/. Danach nur Nachweise/Dokumentation. Vom PO berichtete gezielte Admin-QA bestanden: Lesen freigeben und aufrufen, Klassenwechsel entzieht Freigabe, CRITICAL gesperrt. Grenzen: echtes Backend und Browser-UI, geskriptetes Gateway, eigener MCP-Beispielserver, H2, nur Deutsch; PostgreSQL-V25 separat geprüft, kein echter Modellnachweis. Kein Release/Deployment. Nicht blockierende Folgepunkte: pattern/$ref bleiben gesperrt, 120 s ist ein weiches Budget, Screenreader-Namen der MCP-Häkchen im nächsten regulären UI-PR.

**PO-Entscheidung 21.11.2026 (Chat): weniger testen, Review-Runden begrenzen.** In AGENTS.md unter „Review rounds“ verankert: Schweregrade für jeden Befund; eine Prüfrunde, höchstens eine Nachprüfung nur bei Blocker/Major; Minor/Nit/Info blockieren nicht und lösen weder neue Prüfrunde noch neuen vollen CI-Lauf aus; Nebenbefunde in den nächsten regulären PR; keine Browser-/Praxistests ohne PO-Auftrag (außer vor Release). Anlass: RISK-02 brauchte vier Prüf- und CI-Runden für Kleinigkeiten.

**Stand 21.11.2026: Feinschliff Übersetzung von Servertexten auf main, PR #13, Squash-Merge `fbeecc1` verifiziert.** Letzte Hinweise der Prüfer zu #11/#12: Bezeichnungen (`label`, `categories`, `broadGroups`) nur noch gegen die Liste der Servertexte, nicht gegen das ganze UI-Wörterbuch (eine AD-Gruppe „Dokumente“ bleibt so); `title`/`detail` ohne allgemeine Muster („… fehlt.“); Chat-Antworten nur exakte Treffer (die feste „nichts gefunden“-Antwort). Klasse B. `ci-local.sh` als Nicht-root mit `acl` Exit 0 auf `ecf3dd1`, Evidence `ci/evidence/20261121-093004/`.

**Stand 21.11.2026: Oversharing-Check Stufe 2 (RISK-02) auf main, PR #10, Squash-Merge `1b89aba` verifiziert.** Inhalt breit lesbarer Dateien wird lokal geprüft (IBAN mit Prüfsumme, Kreditkarte mit Luhn, Steuer-ID, Sozialversicherungsnummer DE/US, Personal-/Gesundheitsbegriffe DE+EN); Bericht nur Kategorie + Anzahl, keine Werte in Bericht/Log/DB. Grenzen 20 MB, 200 Seiten, 20 s je Datei, 2000 Dateien und 60 min je Lauf, kein OCR, eigener Parser-Thread (Uploads unberührt); Lesefehler/unbekannte Kodierung = „nicht prüfbar“ (fail-closed). Spec `docs/tasks/RISK-02-oversharing-content.md`. Klasse A: unabhängige Prüfung durch Reviewer- und Security-Agent (nicht Autor) in mehreren Runden, alle Befunde behoben. Praxistest mit 1802 Dateien über Linux-Ordner und echte Samba-Freigabe (3–4 s, Funde wie erwartet, keine Werte im Log); dabei smbj-Pfadlogging auf WARN gesetzt. `ci-local.sh` als Nicht-root mit `acl` Exit 0 auf `7925a2a` (580 Server-Tests, 1 übersprungen; Desktop-Build, cargo check; E2E nicht ausgewählt), Evidence `ci/evidence/20261121-092511/`; Reviewer und Security APPROVED auf `7925a2a`.

**Stand 21.11.2026: Korrektur zu #11 auf main, PR #12, Squash-Merge `7ff631d` verifiziert.** Die Übersetzung von Servertexten erfasste alle Zeichenketten einer Antwort, also auch Nutzerdaten (z. B. Ordner „Gesundheit“ → „Health“; ein übersetzter Pfad hätte an „Ausschließen“ zurückgehen können). Jetzt nur noch Meldungsfelder (`message`, `error`, `detail`, …) und feste Bezeichnungen (`label`, `categories`, `broadGroups`, nur exakte Treffer); Pfade, Namen, Orte bleiben unverändert. Gefunden von der unabhängigen Security-Prüfung zu RISK-02. Klasse B. `ci-local.sh` als Nicht-root mit `acl` Exit 0 auf `ce7fe7a` (543 Server-Tests, 1 übersprungen; Desktop-Build, cargo check), Evidence `ci/evidence/20261121-091756/`.

**Stand 21.11.2026: Servermeldungen auf Englisch auf main, PR #11, Squash-Merge `80b95eb` verifiziert.** Bekannte deutsche Servertexte (Fehler, Abgleich-, Prüf- und Zugriffsergebnisse, Bezeichnungen) werden in der englischen Oberfläche beim Einlesen der API-Antworten übersetzt (`desktop/src/i18n-server-en.ts`, feste Texte + Muster mit Zahlen/Namen); Nutzerdaten bleiben unverändert. Chat antwortet in der Sprache der Frage (Systemanweisung), die feste „nichts gefunden“-Antwort wird in Englisch übersetzt angezeigt. Klasse B. `ci-local.sh` als Nicht-root mit `acl` Exit 0 auf `9fbe53f` (543 Server-Tests, 1 übersprungen; Desktop-Build, cargo check; E2E nicht ausgewählt), Evidence `ci/evidence/20261121-090140/`. Im Browser gegen echten Server geprüft (Oversharing-Hinweis und Gruppenname in EN übersetzt, in DE unverändert). Offen: Installer-/Skriptausgaben weiter deutsch.

**Stand 21.11.2026: Oberfläche Englisch/Deutsch auf main, PR #9, Squash-Merge `6bf2637` verifiziert.** PO-Auftrag: englische Übersetzung und englische README-Screenshots zuerst. Deutscher Text bleibt Schlüssel, Englisch in `desktop/src/i18n-en.ts`, eigene kleine Hilfe ohne neue Abhängigkeit; Sprache folgt dem System, umschaltbar im Kontomenü und auf der Anmeldeseite. `scripts/check-i18n.cjs` läuft vor jedem Build. Offizielles Keplura-Zeichen statt Buch-Symbol in Seitenleiste/Anmeldung. Screenshots neu mit `desktop/e2e/readme_screenshots.cjs`. E2E-Suiten laufen weiter auf `de-DE`. Klasse B. `ci-local.sh` als Nicht-root mit `acl` Exit 0 auf `f88b876` (Evidence `ci/evidence/20261121-002709/`) und nach Korrektur von `check-i18n.cjs` erneut auf `9b77f41` (543 Server-Tests, 1 übersprungen; Desktop-Build, cargo check; E2E nicht ausgewählt), Evidence `ci/evidence/20261121-003606/`. Ein erster Lauf scheiterte nur an fehlender UTF-8-Locale des CI-Nutzers (Umlaute in Testdateinamen), nicht am Code. Offen: Servermeldungen sind in der englischen Oberfläche noch deutsch. Parallel: RISK-02 Inhaltsprüfung auf `feat/oversharing-content` (Server fertig, Oberfläche offen).

**Umzug 20.11.2026:** Dieses Repository (`marcello-conocchia/Keplura`) ist seit
20.11.2026 das Hauptrepo mit sauberem Start (ein Commit). Die bisherige
Historie, alle PRs bis #95 und die Prüfprotokolle (`ci/evidence/`,
`desktop/e2e/evidence/`) liegen im privaten Archiv
`marcello-conocchia/Keplura-intern`. PR-Nummern und Evidence-Pfade in den
Einträgen unten beziehen sich bis einschließlich 20.11.2026 auf das Archiv;
neue PRs zählen hier ab #1.

**Stand 21.11.2026: Sicherheitsupdates Desktop, PR #8 (Klasse A).** DOMPurify 3.4.17, Vite 7.3.8, source-map-js 1.2.4 (Dependabot-Warnungen #1–#11; ersetzt Dependabot-PRs #3–#5). Neu `.github/dependabot.yml`: keine Versions-Updates mehr, Sicherheitsupdates gebündelt als ein PR je Bereich (PO: „aber nicht zu oft“). CI-Nachweis und Security-Prüfung im PR.

**Stand 20.11.2026: H2-Dev-Fehler behoben, PR #7, Merge `fb18d99`.** Dev-Profil baut das Schema mit denselben Flyway-Migrationen wie prod (H2 im PostgreSQL-Modus, Hibernate validiert nur); „Wissen an Chat anhängen“, MCP und Websuche-Einstellungen laufen lokal ohne HTTP 500. Regressionstest `DevProfileSchemaTest`. `ci-local.sh` Exit 0 auf `7275b8c` (Evidence `ci/evidence/20261120-174229/`).

**Stand 20.11.2026: Keplura ist öffentlich** (github.com/marcello-conocchia/Keplura,
Apache-2.0, PO-Go „Yes, go public“). Vor dem Umschalten alle Referenzen erneut
geprüft (5 Commits, nur Inhaber/noreply, keine Zugangsdaten). Aktiv: vertrauliche
Sicherheitsmeldung über GitHub, Secret Scanning mit Push-Schutz,
Dependabot-Warnungen und -Sicherheitsupdates. Agenten-Host frisch geklont (PO).
Archiv `Keplura-intern` bleibt privat. Offen: Branch-Schutz für `main` (PO),
Draft-PR #1 (nachgeholte Reviews aus dem Archiv). H2-Dev-Fehler beim
Wissen-Anhängen: behoben in #7.

**Stand 20.11.2026: Open-Source-Vorbereitung auf main, PR #93 (OPEN-SOURCE-01), Merge `766ad7b` verifiziert.** Öffentliche Doku (README englisch mit Screenshots im Dunkelmodus, `docs/INSTALL.md`, `docs/OPERATIONS.md`, `docs/RELEASING.md`, CONTRIBUTING, SECURITY, CHANGELOG, `.env.example`, PR-Vorlage), Lizenz **Apache-2.0** (`LICENSE`, `NOTICE`, Lizenzfelder in pom/package.json/Cargo.toml), Lizenzinventar `docs/legal/THIRD_PARTY_LICENSES.md` mit Generator `scripts/third-party-licenses.cjs`, `.gitignore` für lokale Agenten-Ordner, CI-Workflow mit read-only Token. Bericht `docs/OPEN_SOURCE_READINESS.md`: Historie inkl. PR-Referenzen ohne Zugangsdaten (keine Rotation nötig), Abhängigkeiten lizenzrechtlich unkritisch; Gesamturteil **NOT READY** wegen offener PO-Punkte B2 (private E-Mail in 197 PR-Kopf-Commits, Empfehlung neues öffentliches Repo mit sauberem Start), B3 (Marke „Keplura“, Herkunft App-Icon), B4 (Sicherheitsmeldeweg beim Veröffentlichen aktivieren). Klasse B; statt vollem `ci-local.sh` Schnellprüfung (`mvn validate`, `cargo metadata --locked`, `npm ci --dry-run`) auf PO-Entscheidung — kein voller CI-Nachweis für #93. Nebenbefund: Dev-Profil (H2) „Wissen an Chat anhängen“ → HTTP 500 (`BadSqlGrammarException`), mit PostgreSQL ok; eigene Aufgabe offen. Repo bleibt privat; Sichtbarkeit nur nach ausdrücklicher PO-Freigabe.

**Stand 19.11.2026: Zugang und Ersteinrichtung im Katalogstil auf main, PR #89 (UI-13) — damit alle Bereiche des UI-Inventars umgestellt.** Anmeldung, Pflicht-Passwortwechsel und Sitzungsprüfung im gemeinsamen Rahmen `AccessShell`; Offline-Hinweis mit „Erneut versuchen“, Meldungen mit role=alert; Ersteinrichtung mit Fortschritt, sichtbaren Feldbeschriftungen, Fehler am Schritt und Fokuswechsel; veraltete globale CSS-Überschreibungen entfernt (betraf auch die Team-Seite aus #87). Klasse A, alle Gates erfüllt: `ci-local.sh` als Nicht-root mit `acl` Exit 0 auf `3d3f7f2` (539 Server-Tests, 1 übersprungen; Evidence `ci/evidence/20261119-210350/`), Reviewer und Security freigegeben. Spec `docs/tasks/UI-13-access.md`, Screenshots `docs/design/ui-access-2026-11-19/` (Serverantworten simuliert). Nicht geprüft: Dunkelmodus, echter Server, OIDC-Rückkehr, Team-Seite nach dem CSS-Aufräumen.

**Vorheriger Stand 19.11.2026: Team im Katalogstil auf main, PR #87, Merge `7122979` verifiziert (UI-12).** Team-Seite mit den Abschnitten Organisationen, Mitglieder & Einladungen und Einladungscode einlösen; seltene Aktionen im „…“-Menü, Dialoge mit Dirty-/Busy-Schutz, echte Lade-/Fehlerzustände, Einmal-Anzeigen mit sichtbarem Kopierfehler. Zusätzlich behoben: Einladungscode wird beim Org-Wechsel im Store verworfen (auch während der Anlage), Startzugang nennt seine Organisation. Klasse A, alle Gates erfüllt: `ci-local.sh` als Nicht-root mit `acl` Exit 0 auf `ed82241` (539 Server-Tests, 1 übersprungen; Evidence `ci/evidence/20261119-202440/`), Reviewer und Security freigegeben, 5 Befunde behoben. Spec `docs/tasks/UI-12-team.md`, Screenshots `docs/design/ui-team-2026-11-19/` (Serverantworten simuliert). Nicht geprüft: Invite-E2E gegen echten Server, Dunkelmodus.

**Vorheriger Stand 19.11.2026: KI-Verwaltung und Systemstatus im Katalogstil auf main, PR #85, Merge `47d897a` verifiziert (UI-11).** Administration → KI-Anbieter, Modelle, Suche & Wissen und Systemstatus als eigene Panels (`desktop/src/components/admin/`); `AdminPanel.vue` nur noch Navigationsrahmen. Sicherheitsregeln unverändert (Schlüssel nur schreibbar, SSRF-Ablehnung nur als Hinweis, Embedding-Standardwechsel mit Bestätigung). Klasse A, alle Gates erfüllt: `ci-local.sh` als Nicht-root mit `acl` Exit 0 auf `1dcccb6` (539 Server-Tests, 1 übersprungen; Evidence `ci/evidence/20261119-180327/`), Reviewer und Security freigegeben, 7 Befunde behoben. Spec `docs/tasks/UI-11-ai-admin.md`, Screenshots `docs/design/ui-ai-admin-2026-11-19/` (Serverantworten simuliert). Nicht geprüft: Admin-E2E (lief nicht im gewählten CI-Umfang), Dunkelmodus, echter Server.

**Vorheriger Stand 18.11.2026: Update-Probe Altinstallation → Keplura bestanden; E2E-Cache-Pfad repariert.** Isolierter Teststack (Projekt `kut`, nur db + server + Mock-Anbieter; Pilotinstallation unberührt): alter Stand `9bfe395` mit alter `.env.production` (21 `INTRACORE_*`), Admin-Login, Anbieter mit gespeichertem Schlüssel, Upload. Neuer Stand `e68ac4d`: direkter `compose up` ohne Umstellung → Start abgebrochen (nur Namen im Log, Schlüsselwert nicht im Log); `install.sh` → 21 Schlüssel umgestellt, Sicherung byte-gleich, Health OK; danach Login mit `KEPLURASESSION`, Anbieter-Schlüssel entschlüsselbar, Dokument-Bytes nach Pfadwechsel `/var/lib/intracore` → `/var/lib/keplura` gleich, Suchabschnitt samt Vektor in der DB erhalten. NICHT geprüft: Such-Anfrage mit Reranker (im Teststack aus), Modelle/Ollama, Desktop-Neuinstallation, echte Pilotinstallation (Deployment = PO). E2E: im CI-Image dieses Rechners fehlen Playwright/Chromium, daher hier nicht lauffähig — gehört auf den Agenten-Host. Dabei gefunden: `ci-local.sh` suchte `playwright-core` nur unter `~/.cache/keplura-e2e`; Rückfall auf `~/.cache/intracore-e2e` ergänzt. ci-local auf `8a0a49c` Exit 0 (539 Server-Tests, 1 übersprungen) — Evidence `ci/evidence/20261118-210913/`.

**Vorheriger Stand 18.11.2026: Gates für die Keplura-Umbenennung nachgeholt, Folge-PR mit Befund-Korrekturen.** `main` @ `de9a6bd` (PR #82): `scripts/ci-local.sh` als Nicht-root mit `acl` (Docker, Image intracore-ci:local, sauberer Klon) Exit 0, 536 Server-Tests (1 übersprungen), nativer Leser, Desktop-Build, `cargo check` — Evidence `ci/evidence/20261118-203037/`; E2E nicht ausgewählt. Unabhängige Prüfung (Reviewer + Security, nicht vom Autor): Security APPROVED, Reviewer CHANGES REQUESTED (keine Blocker). Korrekturen im Folge-PR: `.env.production`-Sicherungen gitignored; nicht umgestellte Compose-`.env` bricht den Start ab statt still ohne Master-Key zu laufen (Erkennung über `INTRACORE_SECRETS_MASTER_KEY`/`_SERVER_HOST_PORT`/`_PROVIDER`); install.sh-Migration (neuer Name gewinnt, export-Zeilen, Rechte/Besitzer, Sicherung nie überschrieben, Temp-Datei aufgeräumt); Rückfall auch für Leser-Pfad und backup/restore; Update nur über install.sh dokumentiert. Folge-PR @ `52ce3ef`: ci-local Exit 0, 539 Server-Tests (1 übersprungen), Installer-Tests 11/11 — Evidence `ci/evidence/20261118-204154/`; Reviewer + Security APPROVED.

**Vorheriger Stand 18.11.2026: Vollständige technische Umbenennung auf Keplura, PR #82 — auf PO-Anweisung gemergt OHNE verbindliches Gate.** Klasse A (Sitzung/CSRF-Cookie, Org-Header, Konfiguration, Installer, Deploy). Java-Pakete `com.keplura`, App-Kennung `com.keplura.desktop`, Binär-/Paketnamen, Cookies `KEPLURASESSION`/`keplura_csrf`, Header `X-Keplura-Org`, Properties `keplura.*`, ENV `KEPLURA_*`. Kompatibilität: Server liest `INTRACORE_*` weiter (Warnung), `install.sh` migriert `.env.production`; unverändert bleiben Compose-Projekt/Volumes, bestehende DB-Namen, HKDF-Salz des SecretCipher, angewandte Flyway-Migrationen, GitHub-Repo, Kanban-Board, Entwickler-Image, historische Nachweise (ADR-0013). GitHub-Repo ist bereits `marcello-conocchia/Keplura` (alte URLs leiten um). Folgen: Desktop-Neuinstallation und Neuanmeldung für alle Nutzer. Einmalige ausdrückliche PO-Ausnahme („merge du“, nach Hinweis auf fehlende Gates): `scripts/ci-local.sh` auf Linux sowie Reviewer- und Security-Prüfung sind NICHT gelaufen und damit NICHT bestanden; Nachweise nur lokal Windows (Server 515/517, 2 umgebungsbedingt; Installer 8/8; Desktop-Build, cargo check). Nachholen: ci-local auf main und unabhängige Prüfung von Cookies/Header/Legacy-ENV-Fallback/Installer-Migration. Keine generelle Aufhebung der Gates.

**Vorheriger Stand 18.11.2026: Anmeldung mit „Angemeldet bleiben“ auf main, PR #80, Merge `cf0cdc0` verifiziert.** Checkbox für Passwort-/Verzeichnis- und Firmenlogin, standardmäßig aus. Mit Auswahl persistentes HttpOnly-Cookie, ohne Auswahl Sitzungscookie. Keine Abmeldung nach 30 Minuten Inaktivität; feste konfigurierbare Höchstdauer von 30 Tagen. Lokale Linux-CI auf Produktstand `7dcc00c` als Nicht-root mit acl vollständig Exit 0: 76 Server-Testklassen, 532 Tests bestanden, ein OCR-Test mangels Tesseract übersprungen; Rechte-Helfer, Desktop-Build und Linux-Tauri-Check bestanden. Evidence `ci/evidence/20261118-200407/`; erster NPM-Cache-Umgebungsfehler unter `20261118-200001/` erhalten. Unabhängige Code-/Security- und gezielte QA-Freigabe auf finalem PR-Head `3127d52`, keine offenen Befunde. Browser-QA 4/4 mit simuliertem HTTP; keine native oder echte IdP-Wiederherstellungsabnahme. Serverneustarts beenden Sitzungen weiterhin. Kein Release/Deployment. Frühere uncommittete Persistenzarbeit bleibt separat; nächste fachliche Arbeit richtet sich weiter nach der bestehenden Roadmap. Spec: `docs/tasks/AUTH-REMEMBER.md`.

**Vorheriger Stand 18.11.2026: Produktname Keplura, PR #78.** Der Inhaber bestätigt die Umbenennung und beauftragt die Durchführung. Klasse B: Produktnamen und Texte in Oberfläche, Installer-Anzeige, Server-Metadaten, Assistent, Exporten und aktuellen Anleitungen. Technische Kennungen, Konfiguration, Daten, Repository-URL und historische Nachweise bleiben erhalten. Lokale Linux-CI auf `32b8696` als Nicht-root mit Java 21, Cargo und `acl`: Exit 0; 75 Server-Testklassen, 529 Tests bestanden und ein OCR-Test mangels Tesseract übersprungen; sieben native Rust-Tests, Desktop-Build und Linux-Tauri-Check bestanden. Evidence: `ci/evidence/20261118-162140/`. E2E und native Installer wurden nicht ausgeführt. Danach nur Dokumentation und Nachweise ergänzt; kein erneuter CI-Lauf nach der Lean-Regel. UI-Aufnahme: `docs/design/keplura-2026-11-18/login.png` (Anmeldeseite ohne Backend-Verbindung, kein Login-Funktionstest).

Historischer Stand: 2026-11-15, `main@a6ae561` (Gesamtübernahme aus PR #64). Der bisherige gestapelte Funktions- und UI-Stand bis einschließlich Websuche/MCP/Verzeichnis ist auf main übernommen. Alte Branch-/Gate-Angaben unten dokumentieren den jeweiligen historischen Prüfstand. Pflegepflicht: jede Haupt-Aufgabe aktualisiert diese Datei nach Merge (AGENTS.md § Task rules).

**Neu auf main (16.11.2026):** Sicherheitskorrekturen aller sieben Befunde aus dem Security-Review (#72, Bericht #71; u. a. hoher Befund S-3 erweiterte POSIX-ACL, Linux-Ordner nur noch über lokalen Rust-Rechteleser, NFS vorerst gesperrt), Quellen-Frische in Zitaten (#67), Excel/PowerPoint als Dokumenttypen (#70). Offen: PR #73 (Klartext-Gründe für gesperrte Linux-Dateien) und nachträgliche Prüfung von F-1 aus #70 durch einen unabhängigen Prüfer; CI muss als Nicht-root laufen (root umgeht Dateirechte im Rechte-Test).

**Neu auf main (15.11.2026): Oversharing-Check (RISK-01) und OCR für Scans (OCR-01).** Oversharing-Check: Administration → Datenquellen → „Oversharing prüfen“ (auch im Assistenten, Schritt „Rechte“) zeigt vor der Übernahme breit lesbare und nach Namen sensibel wirkende Dateien und schließt sie aus; Spec `docs/tasks/RISK-01-oversharing-check.md`, Migration V24. OCR: gescannte PDF-Seiten werden lokal per Tesseract (deu+eng) gelesen, Seitenzitate bleiben erhalten; Server-Image +116 MB; Spec `docs/tasks/OCR-01-scans.md`. Beide per einmaliger PO-Ausnahme OHNE Reviewer-/Security-/QA-Gate gemergt (siehe PO-ENTSCHEIDE). Offen: unabhängige Review/Security beider Features (Klasse A), echter SMB-Lauf des Checks, Chat-Zitat aus Scan gegen echtes Modell, OCR im Produktions-Image, CI auf dem finalen OCR-Stand. Nächste Schritte laut Produktstrategie: Rechte-Nachweis („Warum sieht Anna diese Datei?“), Inhaltsprüfung als Stufe 2 des Checks; parallel: Quellen-Frische im Zitat.

**Neuer PO-Auftrag 15.11.2026: Quellen-Frische (Klasse B, PR #66):** eigener Branch `feat/source-freshness` von `origin/main@ff18bd9`. Additives `sourceUpdatedAt` in Suche/Zitaten/Vorschau; Original-Änderungszeit der Ablage, sonst Upload-Datum. Gemeinsame ruhige Anzeige „Stand: …“, ab mehr als drei Jahren neutraler Hinweis. Keine Migration oder Rechteänderung, ausdrücklich gesperrte Pfade unverändert. Spec `docs/tasks/SOURCE-FRESHNESS.md`. CI-Nachweis auf finalem SHA und Screenshot werden im Feature-PR verlinkt; kein Merge ohne PO-Blick. Frühere Ausnahme gilt hier nicht.

**Übernahme verifiziert:** PR #64 wurde als Squash-Merge `a6ae56185f236366b05e5cef852750af79093a43` nach main übernommen; Remote anschließend abgerufen und vollständiger Dateibaum gegen den freigegebenen Head `a379c95` verglichen (identisch). Keine Veröffentlichung/Installation/Deployment. Einmalige ausdrückliche PO-Ausnahme für fehlende vollständige CI und unabhängige Reviews; diese Prüfungen sind dadurch NICHT bestanden. Aktuelle Nachweise bleiben Build, gezielte UI-Suiten und die dokumentierten Grenzen. Der restliche UI-Redesign-Auftrag bleibt offen.

**Nächste Arbeit:** UI-Inventar vollständig umgestellt (#85 KI-Verwaltung/Systemstatus, #87 Team, #89 Zugang/Ersteinrichtung); offen: Gesamtabnahme im Dunkelmodus und gegen echten Server, E2E-Suiten (admin/invite/chat) einmal vollständig laufen lassen; Sitzungswiederherstellung prüfen. S-1 (Admin-DELETE-CORS) ist seit #72 (16.11.) behoben. Vollständige CI und unabhängige Reviews vor folgenden regulären Merges wieder verbindlich, native Plattformprüfungen vor Release. Keine pauschale Ausnahme für Folgeaufgaben.

Diese Datei ist die einzige autoritative Statusquelle neben Repo-Log, Kanban-Board
`intracore` und GitHub (PRs #1–#51). Agent-Memory ist KEINE Projektquelle.
Detail-Specs je Meilenstein: `docs/ROADMAP.md` — hier steht nur Stand + Beweispfad.

**Verbindungen im Katalogstil implementiert:** Produktstand `d8cc94d` auf `feat/ui-connections`, gestapelt auf `875c83d` (Datenquellen/PR #62). Websuche mit gegliederten Einstellungen und gespeichertem Testzustand; MCP mit Verbindungsdialog, Werkzeug-/Bereichsfreigaben und Journal; Verzeichnis mit einheitlichen Listen und Anlage/Bearbeitung/Nachschlagen. Gemeinsame Status-, Fehler-, Busy-/Dirty- und Menüfokusverträge. Build grün, 34/34 gezielte Verbindungspunkte; erste drei nur echte QA-Lesezugriffe, übrige HTTP-Antworten simuliert. Basisregression 17/17 vor der letzten lokalen Umbruchkorrektur. Manuell alle drei Ansichten und zwei Anlagedialoge betrachtet. Keine echten Verbindungen/Zugangsdaten/Freigaben geändert. Evidence `docs/design/ui-connections-2026-11-15/README.md`, Spec `docs/tasks/UI-10-connections.md`. Vollständige CI, echte Connector-Gesamtabnahme und unabhängige Reviews offen. Zusätzlich Sitzungswiederherstellung nach Browser-Reload prüfen: generische Identität ohne Adminnavigation beobachtet, reguläres Wiederanmelden hilft. Kein Merge/Release/Deployment; nächster verbleibender UI-Umfang laut Inventar u. a. KI-Verwaltung, Betrieb, Team und Zugang/Onboarding.

**Datenquellen nach PO-Rückmeldung implementiert:** `feat/ui-datasources` auf `60eff80`. Neue Quellenübersicht mit getrenntem Betrieb/Abgleichsergebnis, Filtern, Zeilenmenüs und vollständigen Lade-/Fehler-/Busy-Zuständen. Assistent auf PO-Wunsch mit weniger Trennlinien; mobile Adminnavigation kompakt. Build grün, 27/27 gezielte Browserpunkte; nur der erste Lesezugriff echt, Schreibvorgänge und Probelauf ausdrücklich simuliert. Evidence `docs/design/ui-datasources-2026-11-15/README.md`, Spec `docs/tasks/UI-09-datasources-layout.md`. Kein echter Connector- oder DELETE-Nachweis, vollständige CI und unabhängige Gates offen. Neuer autorisierter Folgeauftrag: Websuche, MCP-Server und Verzeichnis im selben Katalogstil.

**Aktuell 15.11.2026: UI nach konkreter Browser-Rückmeldung.** `feat/ui-base@7e29b00` (Entwurf PR #59): gemeinsame Bedienelemente, echte Bestätigungsdialoge, konsolidierte Suche. Neue Basisprüfungen 17/17 auf dem ersten Produktzwischenstand, Assistent 34/34 und A11y 12/12 vor dem folgenden Chatumbau. Beide vollständigen CI-Anläufe wurden wegen Rechnerbelastung beim Spielen unterbrochen; KEIN vollständiges grünes CI für diesen Stand. Ein echter Chat-Modelllauf war zuvor rot („37 Tage“ fehlte) und wurde anschließend unterbrochen; keine vollständige neue Chat-Funktionsabnahme. Belege und Grenzen: `docs/design/ui-base-2026-11-15/README.md`.

**Wissensansicht nach PO-Browserkommentar umgesetzt:** `feat/ui-knowledge`, gestapelt auf Chat-Zwischenstand `df8e8ab` (PR #60). Basiswahl vertikal auf breiten Fenstern, kompakt darunter; Titel/Anzahl, Upload und breite Suche, echte Dokumenttabelle mit dauerhaften Aktionen; System-1.0-Tokens. Ladezustand und Request-/Scope-Schutz für verspätete Dokumentlisten im Frontend ergänzt. Build grün; Layout-/Zustandsprüfung 12/12, anschließende Chat-Regression 14/14 und Basisregression 17/17 gegen QA. Suchantworten und Stressdateien sind simuliert, echter Download/Listen und Dialog-Abbruch geprüft; kein echter Upload/Reindex/Endgültig-Löschen in diesem Lauf. Belege `docs/design/ui-knowledge-2026-11-15/README.md`, Spec `docs/tasks/UI-08-knowledge-layout.md`. Gesamte lokale CI sowie unabhängige Reviews und native Prüfung offen. Nächste noch nicht vollständig gestaltete Bereiche: Team, Administration und Zugang/Onboarding gemäß Gesamtinventar. Der vollständige Redesign-Auftrag ist noch nicht abgeschlossen.

**Neue bindende PO-Richtung:** ein einziger Einstieg „Neuer Chat“, allgemein nutzbar; Wissen, Datei und Web sind optionale Ergänzungen. `feat/ui-chat-layout`: kompakter Composer, Plusmenü, feste Hauptnavigation vor dem Verlauf, neutraler neuer Chat. Build grün, gezielte Browserprüfung 14/14, Senden/Stoppen ausdrücklich mit simulierter Antwort ohne Modellaufruf. Spec `docs/tasks/UI-06-chat-layout.md`, Screenshots `docs/design/ui-chat-layout-2026-11-15/`. Der Inhaber priorisiert jetzt die gedrängte Wissensansicht: strukturieren und dabei den Designkatalog anwenden. Dieser Folgeauftrag ist autorisiert; keine erneute Richtungsfreigabe erforderlich. Gesamtes Redesign bleibt offen. Kein Merge, Release oder Deployment; unabhängige Gates offen.

**Phase 4 vom Inhaber abgenommen (15.11.2026, „Ja, abnehmen“).** Abnahme betrifft das validierte Designsystem in Chat/Quelle/Assistent; sie ersetzt keine unabhängigen Gates und ist keine Merge-Freigabe. P05 wurde anschließend beauftragt. Chat, Quellenpanel, großer Datenquellen-Assistent und Primitive/Tokens real geprüft; 12 Produktfehler gefunden und behoben (u. a. zwei in der Übergabe nur behauptete Fixes, Doppel-Escape umging Dirty-Schutz, verdeckte Felder/Chat bei geringer Höhe, Zielgrößen). Browserläufe gegen QA mit echtem Modell: Assistent 34/34, Chat 31/31, A11y 12/12; Belege `docs/design/ui-validation-2026-11-15/README.md`, Prüfliste V01–V15 in `docs/tasks/UI-04-design-validation.md` (V03 teilweise: MCP-Rückfall nicht erneut geprüft; V08 SharePoint offen). Lokales CI `ci-local.sh --with-e2e` Exit 0 auf `7bd2304`, Evidence `ci/evidence/UI-04-20261115-144820/`. Neuer Befund S-1: Server-CORS `/api/v1/admin/**` ohne `DELETE` (Browser-Dev-Modus), eigene Aufgabe mit Security-Review. Unabhängige Reviewer-/QA-/Security-Gates offen. P05 implementiert, noch nicht vollständig abgenommen; kein Merge.

**Vorheriger Folgeauftrag: Phase 3 – Designsystem (15.11.2026).** Mit „Ja fang an mit Phase 3“ ausdrücklich beauftragt. Soll-System definiert: `docs/design/UI-DESIGN-SYSTEM-2026-11-15.md`, `UI-COMPONENT-CONTRACTS-2026-11-15.md`, `UI-MIGRATION-2026-11-15.md`. Eine maschinenlesbare Tokenquelle, acht Vertragsfamilien, alle 36 Vue-Dateien und 109 Inventar-IDs zugeordnet. 160 erlaubte Farbpaare berechnet; isolierter Katalog in Hell/Dunkel, schmal und bei geringer Dialoghöhe betrachtet, Fokus-Rückkehr und Root-Reflow dort geprüft. Evidenz/Grenzen: `docs/design/system-v1/README.md`. Branch `feat/ui-system`, eigener Diff gegen `feat/ui-research` reine Dokumentation/Referenz; Produktcode und ursprünglicher Umsetzungstracker unverändert. Keine Produkt-/CI-/A11y-/Review-Freigabe. Phasen 4–7 offen, nächster eigener Auftrag P04 (Chat/Assistent validieren), kein automatischer Beginn/Übertragen auf Fachseiten, kein Merge.

**Vorheriger Folgeauftrag: Phase 2 – Recherche und Richtung (15.11.2026).** Vom Inhaber mit „Starte mir Phase 2“ beauftragt. Recherche: `docs/design/UI-DESIGN-RESEARCH-2026-11-15.md` (16 Primärreferenzen, fünf veröffentlichte Abbildungen betrachtet). Richtung: `docs/design/UI-DESIGN-DIRECTION-2026-11-15.md`. Alle 109 Inventar-IDs zugeordnet, Umsetzungs-/Prüfstatus offen. Dokumentprüfungen/Grenzen: `docs/design/ui-research-2026-11-15/README.md`. Branch `feat/ui-research`, PR #56, reine Dokumentation. Keine Produkt-/CI-/QA-Freigabe.

**Abgeschlossene Bestandsaufnahme: Phase 1 und Planung (15.11.2026).** Vor der Recherche wurde die vollständige Bestandsaufnahme erstellt. Auditbasis ist `2de0a8a` (bisheriger UI-Entwurf, keine neue Designabnahme). 36 Vue-Dateien und 527 Elementstellen statisch erfasst, 32 Ansichten/Overlays ohne Datenänderung geöffnet. Inventar: `docs/design/UI-INVENTORY-2026-11-15.md`; Reihenfolge/Abnahmeschranken: `docs/design/UI-REDESIGN-PLAN-2026-11-15.md`; Tracker mit allen Einträgen offen: `docs/design/ui-audit-2026-11-15/coverage.json`. Kein Produktcode geändert. Die folgenden früheren UI-Aufträge sind historischer Bestand.

**Neuer PO-Auftrag: gesamtes UI modernisieren (15.11.2026).** Eigenes Worktree/Branch `feat/ui-modern`, Funktionsbasis `d541ce1` aus PR #53. Gemeinsame Gestaltung für Login, Chat, Navigation, Wissen, Team und Administration; MCP kompakt und aufklappbar. Elf Browseransichten inklusive Dark Mode und Handy sowie vier MCP-/Websuche-Funktionsschritte bestanden. Spezifikation: `docs/tasks/UI-01-modern-workspace.md`. Eigenes abschließendes CI-Gate im UI-PR; keine Übertragung der alten CI-Freigabe, kein Merge.

**Vorheriger Funktionsstand am 15.11.2026:** Die verfügbaren DS-, Chat-/Websuche- und
MCP-Funktionsprüfungen sind lokal bestanden; Einzelstatus und nicht prüfbare
Punkte stehen in den drei Aufgaben-Prüflisten.
Behoben sind Such-SQL, parallele Anhänge, Dateikontext trotz leerer Basis,
PDF-Überlauf, schlüssellose Websuche-Einstellungen und begrenztes Einlesen.
MCP ist gegen offiziellen Beispielserver + qwen2.5 geprüft; der normale
Chat-Rückfall funktioniert mit echtem TinyLlama ohne Werkzeugaufruf.
Werkzeugfreigaben, Journal und parallele Konfigurationsänderungen abgesichert.
449 Server-Tests in 66 Klassen, Frontend und Linux-Tauri sind bestanden.
Alle acht bestehenden E2E-Suiten bestehen nach Anpassung einzeln, einschließlich
nativer Anmeldung/Sitzungswiederherstellung und tatsächlicher Hell-/Dunkel-Farben.
Importierte Quelle mit zitierter KI-Antwort und Bewertungsstatistik im Browser grün.
Der verbindliche abschließende Gesamtlauf wird auf unverändertem PR-Head geprüft;
genaue SHA, Exitstatus, Matrix und Protokoll stehen im
[Draft-PR #53](https://github.com/marcello-conocchia/Keplura/pull/53).
Frühere/gezielt ausgeführte Läufe ersetzen diesen Nachweis nicht.
SharePoint/Entra-Testtenant, echte DFS-/NFS-Topologie sowie unabhängige
Security-/QA-/Reviewer-Freigaben bleiben offen. Keine Merge-Freigabe.

**Fortsetzung am 15.11.2026:** Der Inhaber hat mit „weiter“ fortgesetzt.
DS-Browser: Verzeichnis über Formular anlegen und Datenquellen-Assistent mit
Statusprüfung genau der neuen Quelle grün. Echte unlesbare SMB-ACL sperrt
bereits importierte Dateien. Laufender Abgleich per Prozessabbruch unterbrochen:
Neustart erkennt den Abbruch, erneuter Lauf grün. Gruppen-/Kontorechte bestehender
Sitzungen nach 265 Sekunden entzogen (Testintervall fünf Minuten), deaktiviertes
AD-Konto kann sich nicht anmelden. Evidence `ci/evidence/DS-01-20261115/`.
CHAT-01 und MCP-01 sind ebenfalls geprüft. Neue Übergabe:
`docs/HANDOFF-2026-11-15.md`. Unabhängige Reviews bleiben offen.

**Historische ÜBERGABE / Pause am 14.11.2026:** Der Inhaber möchte schlafen; Arbeit bis
zu seiner Fortsetzung pausiert. Neuer ausdrücklicher Auftrag: den in der Cloud
erweiterten Branch prüfen, Reihenfolge CI → DS-01 → CHAT-01 → MCP-01 → E2E,
kleine Commits und Push, kein Merge. Diese Abnahme ersetzt die frühere lokale
UI-Arbeitspriorität; ältere Abschnitte unten sind historische Nachweise.

- Standard-CI auf `9a28e01`: vollständig grün, 416 Tests / 57 Klassen,
  Frontend und Linux-Tauri; Evidence `ci/evidence/20261114-221256/`.
  E2E war nicht ausgewählt. Nach den folgenden Produktfixes noch KEIN voller Lauf.
- DS-01 teilweise real abgenommen: OpenLDAP, Samba AD über LDAPS mit Test-CA,
  verschachtelte Gruppen, Linux/SMB-Rechte, zwei Konten, Rechteentzug nach
  Abgleich, PostgreSQL/hybride Suche, Qualität und Browser-Assistent.
- Sicherheitsfixes: lokale Quellwurzel und POSIX-Rechteklassen berücksichtigen,
  Symlink-Ausbruch verhindern, AD-Referrals ignorieren ohne ihnen zu folgen,
  kaputte SIDs verwerfen, unbekannte ACL ohne doppelte Datenbankzeile sperren,
  fehlenden SMB-Sicherheitsdeskriptor nicht als öffentlich behandeln.
  Zehn zusätzliche gezielte Tests bestanden. DS-Prüfliste enthält Restpunkte.
- CHAT-01, Websuche in IntraCore und MCP-Abnahme stehen noch aus; SearXNG
  liefert echte JSON-Treffer, offizieller Beispiel-MCP-Server ist vorbereitet.
- Kein fertiger Merge-Kandidat: finale CI/E2E sowie unabhängige Reviews offen.
  SharePoint benötigt einen Testtenant, der hier nicht eingerichtet ist.

Einstieg für die Fortsetzung: `docs/HANDOFF-2026-11-14-pilot.md`, Abschnitt
„Zwischenstand und Pause“. Die ursprüngliche Pilotinstanz auf 18080
wurde nicht aktualisiert. Die isolierten QA-Container werden zur Pause gestoppt;
Daten und Volumes bleiben erhalten.

## Aktueller Auftrag des Inhabers — 14.11.2026

Diese Reihenfolge ersetzt die älteren Prioritäten und UI-Freeze-Vermerke weiter
unten; die historischen Nachweise bleiben erhalten:

1. Server-Paket: umgesetzt, echte Installation noch abzunehmen.
2. Browser-Version: umgesetzt (ADR-0011).
3. Grundlücken und Wissen-Seite: umgesetzt.
4. **Erster Pilotkunde mit Hand-Upload: jetzt.** Reihenfolge: echte Installation
   mit `bge-m3` und `qwen2.5:7b` → hybride Suche/lokaler Reranker/strukturiertes
   Chunking/keine unbelegten Antworten → Quellen-Vorschau → Team/Admin/Login,
   Wissensbasis im Composer und mobile Sidebar → Erst-Admin-Onboarding,
   Backup/Restore im Admin-Bereich und Antwortbewertungen.
5. Erst danach Datenquellen nach ADR-0012: AD/LDAP/Entra, LDAP-Login,
   SMB/NTFS/DFS und Linux/NFS/POSIX-ACL, anschließend SharePoint; nur lesend,
   Berechtigungsfilter in der Datenbankabfrage, Einrichtung mit Assistent.

Arbeitsweise: lokal im vorhandenen Repository, eigener Branch von `main` pro
Feature, Zwischencommits, deutsche verständliche Oberfläche, Build und Start
nach jedem Feature, kurze Meldung mit Screenshot. Ein laufender lokaler
Feature-Branch ist keine Merge-Freigabe; die Gates aus AGENTS.md bleiben offen.

### PILOT-01 — echte lokale Installation abgenommen, Merge-Gates offen

Spec: `docs/tasks/PILOT-01-installation.md`. Echter Installer mit GPU-Overlay
erfolgreich, eigener Compose-Stack mit persistenten Volumes auf Port 18080.
Die vorhandene Entwicklungsinstanz auf 8080 bleibt erhalten. `bge-m3` und
`qwen2.5:7b` lokal geladen; pgvector verwendet `vector(1024)`. Echter Hand-Upload,
asynchrone Indexierung, semantische Suche und korrekte Antwort mit Quelle sind
belegt, ebenso Browser-Anmeldung, Neustart und wiederholte Installation ohne
Änderung der Zugangsdaten oder Datenverlust.

Bereits geprüft: sieben Installer-Regressionsfälle grün (Argumente, gestoppte
Engine, Passwort nicht in Ausgabe, Wiederholbarkeit, Portquellen, fehlender und
ungültiger Port). Zusätzlicher echter Docker-Build bestätigt, dass `.git`,
`.devenv`, `.env.production`, Desktop-`.env`, Host-`node_modules` und Tauri-
`target` nicht im Build-Kontext stehen. Kontext nach Korrektur: 7,49 MB.
`deploy/pilot-check.cjs`: 11 echte Abnahmeschritte grün. 5/5 Tests des Prüflaufs
verhindern falsches Grün bei Memory-Fallback, fehlenden Quellen, unvollständiger
Übertragung und falschem Antwortfakt. Server-Basis im Linux-Build-Container:
399 Tests / 54 Klassen grün. Native Windows-Prüfung scheitert am Symlink-Recht;
der entsprechende Sicherheitsfall ist unter Linux grün. Evidence und Screenshot:
`ci/evidence/PILOT-01-20261114/`. Kein vollständiger `ci-local`-Lauf, keine
unabhängigen Freigaben und kein Merge; Kunden-DNS/HTTPS hier nicht eingerichtet.
Nächste Produktaufgabe: Schritt 4b, bessere belegte Antworten.

### PILOT-02 — bessere belegte Antworten lokal abgenommen, Merge-Gates offen

Eigener Worktree und Branch `feat/pilot-answer-quality` ab `main@43302d3`;
Spec: `docs/tasks/PILOT-02-answer-quality.md`. Abnahme mit dem Image
`intracore-server:pilot-quality`; anschließend durch PILOT-03 ergänzt.

- PostgreSQL: deutsche Volltextsuche + pgvector mit Reciprocal Rank Fusion.
  Echte SQL-Probe zeigt einen passenden Volltexttreffer trotz absichtlich
  irreführendem Vektor; deutsche Wortformen und alle vier Tenant-Pins geprüft.
- Lokaler CPU-Reranker: TEI 1.9.4 / `BAAI/bge-reranker-v2-m3` mit gepinnter
  Modellrevision, internem Port, persistentem Cache und begrenzten Antworten.
  Passender Testtext 0,9996, unpassender 0,000016; Ausfall ist ein Fehler.
- Feste Nichtfund-Antwort ohne Chat-Modellaufruf bei fehlenden relevanten
  Quellen; gespeichert mit leerer Quellenliste. Freie Chats bleiben erhalten.
- Abschnitts- und PDF-Seitenmetadaten in Index, Suche und Chat-Zitaten (V13).
  Echter PDF-Upload nennt Seite 2; keine erfundenen Seiten für DOCX/TXT/MD.
- Echte Abnahme 7/7 grün; Server vollständig unter Linux: 407 Tests / 55 Klassen,
  0 Fehler, 0 übersprungen; Frontend-Typecheck/Build und Server-Image grün.
  Screenshots und Protokolle: `ci/evidence/PILOT-02-20261114/`.

Vor dem Start wurden Datenbank und Uploads lokal gesichert. Kein Merge, kein
vollständiges `ci-local`-/Packaged-Gate, keine unabhängigen Freigaben behauptet.
Nächste Produktaufgabe: Schritt 4c, Dokumentvorschau rechts mit Quellen-Sprung.

### PILOT-03 — Quellen-Vorschau lokal abgenommen, Merge-Gates offen

Branch `feat/pilot-source-preview` ab main, Antwortqualität als Voraussetzung
auf dem Feature-Branch integriert. Spec: `docs/tasks/PILOT-03-source-preview.md`.
Die Pilotinstanz auf 18080 verwendet jetzt `intracore-server:pilot-preview`.

- Klick auf Chat-Quelle oder Suchtreffer öffnet rechts eine als Textansicht
  bezeichnete Dokumentvorschau; echte PDF-Seite/Abschnitt und zitierte Passage
  werden markiert. Originaldownload bleibt vorhanden. Index-Überlappung wird
  für die Lesedarstellung ohne Verlust der zitierten Passage entfernt.
- Neuer GET-Endpunkt mit Session, vollständigen SQL-Tenant-Pins, maximal 21
  Textblöcken, Positionsprüfung, no-store und nosniff. Kein Parser-/Modellaufruf.
  Alte Positionen, fehlende Rechte und Dokumente ohne Text werden ehrlich behandelt.
- Echte Browserprüfung: PDF-Seite 2, Escape mit Fokusrückgabe, literal dargestelltes
  Script-Beispiel ohne Script-Element, Handybreite 390 px mit Fokusbegrenzung.
- Frontend-Typecheck/Build, finales Server-Image und echte API grün. Vollständige
  Linux-Server-Suite: 412 Tests / 56 Klassen, 0 Fehler, 0 übersprungen.
  Evidence und Screenshots: `ci/evidence/PILOT-03-20261114/`.

Kein Merge und keine vollständigen ci-local-/Packaged-/unabhängigen Gates
behauptet. Nächste Produktaufgabe: Schritt 4d, Oberfläche fertigstellen.

## STATUS (was fertig ist — alles gemergt in main, PR-Gates auf GitHub)

| Meilenstein | Stand | Beweis (Commit / PR / Karte) |
|---|---|---|
| M0 Foundation (Desktop+Server+Contracts, Builds, E2E-Anker) | komplett 2026-09-03 | PRs #1/#2 (bd2d091, 2ffec4b), Evidenz 1efbdad |
| M1 Server-Basis (health, profiles, Test-Harness) | komplett 2026-09-03 | 0b17a2c, 38d532f, 4e23a40 (t_705c2c9e, t_0d040362, t_2debf12a) |
| M2 Identity & Tenancy (Argon2, Sessions, Orgs, Isolation) | komplett (OIDC-Zweitpfad 09.09. gemergt) | 6b22f86→3d29d7f (t_c6c1e325…t_05f43867); OIDC: d4b04a0 (Zeile OIDC-M2-Tail unten) |
| M2-POLISH + M3-HARDEN | komplett | a1b82bf (t_b39d57ae), 82d87e5 (t_c0235a04) |
| M3 Spaces & Knowledge (pgvector, KBs, Upload, RAG-Suche, UI) | komplett 2026-09-05 | 3dce57d, 25b5bbe, 8804e70, 4397385, ec628cd (t_89b63b4f…t_6bdfe8ae) |
| M4 Chat & Model-Gateway (M4a Gateway, M4b Chat/SSE, M4c Provider-presets) | komplett 2026-09-06 | 992a86c (t_7fa3b9c6), 8b5eeda (t_037a0960), f726cc0 (t_38dd77a9), PRs #24/#25/#27 |
| Design-System 'Soft Structure · Apple Refined' | verbindlich | 450fb9f (t_dd0c94e5), docs/DESIGN.md, PR #21 |
| UI-1 + UI-3 (Tokens/Komponenten, Knowledge-Views) | komplett | 032d3a0 (t_80c103f4, PR #22), 68e0c39 (t_8c504a0b, PR #23) |
| MVP-Audit (Doku auf echten Stand) | komplett | 6aa2b04 (t_37d48f0f, PR #26) |
| MVP-5 Parser: PDF+DOCX via Tika, Zip-Bomb/Timeout-Gates | komplett 2026-09-07 | 6b6407c (t_da9b5d07, PR #28) |
| SEC-2: CSRF double-submit + Org-Invites mit atomarem Redeem | komplett 2026-09-07, QA 24/24 am packaged Binary | 63fd971 (t_94554446, PR #29; QA t_ea740e1f) |
| CI-LOCAL: verbindliches lokales Gate scripts/ci-local.sh | komplett 2026-09-07 | 7e662f5 (t_71473c70, PR #30), ci/evidence/, docs/development.md |
| UI-POLISH-1 (letzter UI-Task): Create hinter '+'-Dialogen, gedeckelte Wissensspalte, ruhige Suche, Chat-Empty-State/Composer | komplett 2026-09-08 — **UI-FREEZE aktiv: nur noch echte UX-/Rendering-Bugs** | 10d5413 (t_596e3195, PR #32; Reviewer+QA auf 0510fcd, ci-local Evidence 20260907-194417) |
| DEPLOY-BUNDLE: Prod-Compose + Server-Dockerfile, getestetes Backup/Restore mit echter Integritaetspruefung, Monitoring-Doku, Release-Checkliste | komplett 2026-09-08 | fefe61d (t_bc138a04, PR #34 @a695ecb; Reviewer Stub-Runtime + Security-Negativprobe bestanden) |
| ADMIN-KI (PO-Spec 08.09.): Admin-Bereich nur fuer globale ADMIN-Rolle (Fresh-Read-Guard), KI-Provider-/Modell-CRUD in DB (.env nur noch Bootstrap), write-only Secrets (HKDF+GCM), RAG/Embedding-Wahl ohne Auto-Reindex, Systemstatus, SSRF-Guard default-dicht inkl. ULA/CGNAT, Start ohne Provider moeglich | komplett 2026-09-08 | d052e5e (t_0b34910a, PR #37 @ Produkt c18b6d0/Head 2fc81e4; ADR-0008 2cb839d; Reviewer R2 + Security empirisch, ci-local EXIT 0 Evidence 20260908-140621 — admin_flow_e2e 19/19 = QA-Nachweis laut PO-Spec ohne separates QA-Gate) |
| CHAT-POLISH (PO-go 09.09., UI-Freeze-Tauung NUR Chat-Panel): Markdown-Rendering hinter DOMPurify-XSS-Wand (http/https/mailto+, on* tot, Link-Interception), Copy/Retry-Aktionen, Code-Block-Copy, Quellen-Chips OHNE Roh-Score im Lesefluss, Empty-State-Chips, Stream-Caret | komplett 2026-09-09 | 82ebee7 (t_cfb8db22, PR #39 @ Produkt 48861a7/Head 067fd20; Reviewer+ci-local nachgebaut, Security-Gate vom Orchestrier direkt nach 3x Provider-400-Kaskade der Dispatcher-Laeufe (Protokoll auf t_d1f6a783), QA 12/12 Steps + XSS-Negativlegs an gebauter App) |
| DARK-FS (PO-Freigabe 09.09., UI-Freeze-Ausnahme): Dark-Mode-Token-Paar (html[data-ic-theme], alle Farb-/Schatten-Tokens dunkel ueberschrieben, keine Rohfarben ausserhalb theme.css) + theme-store (light/dark/system, localStorage, Pre-Paint-Skript gegen FOUC), Vollbild via Tauri setFullscreen (F11/Escape, Sidebar- + Login-Controls); Capability-Delta genau core:window:allow-set-fullscreen, Server-Diff 0 Dateien, Testids 172→174 ohne Loeschungen; Randfall dokumentiert: Theme-Persist ist geraetebasiert, nicht pro Nutzer | komplett 2026-09-09 | df270c6 (t_52b043aa, PR #41 @ Produkt 1b8cb7a/e419315, Head 9db23cb; Reviewer-Approval auf 9db23cb inkl. Nachbau dark 10/10 + dark-packaged 8/8; ci-local --with-e2e EXIT 0 Evidence 20260909-014006; QA t_3a6f26bc 49/49 Schritte unter echtem WM openbox an gepacktem Binary, 0 Findings) |
| RELEASE-GATE-1 (Linux-Anteile des Release-Gate-Durchlaufs, docs/RELEASE_CHECKLIST.md) | Linux-Gates abgearbeitet 2026-09-09 — KEIN Release-Schnitt; Restmenge ausstehend: echter compose-up auf Docker-Box, Win/mac-Builds auf PO-Build-Box, Signing/Notarisation, Gate 5 (PO-only) | a055642 (t_feb55c4f, PR #43 @ Produkt f4a8c81/Head 94ea4ad; Gate-1 ci-local --with-e2e EXIT 0 x2, Evidence 20260909-085544 auf 0fddde5 + 20260909-093000 auf f4a8c81, je 16 Stufen PASS; Versions-Beleg 0.1.0 via API + Sidebar-Pill im laufenden UI; deb SHA256 4fa337e0... QA 11/11 am entpackten Binary gegen geseedten Prod-Jar, t_c9c1c20d; G3-Komponentenlauf inkl. Backup/Restore + scratchdb-Gegenprobe; G4 secrets-frei; echter Befund gefixt: .env.production.example:97 Scrubber-Artefakt brach dotenv -> f4a8c81; Reviewer-Runde-2-Approval nach 17→16-Befund) |
| OIDC-M2-Tail (PO-Sequenz 09.09. Schritt 2): zweiter Login-Pfad OIDC auth code + PKCE — Server /api/v1/auth/oidc/* (providers/begin/callback/exchange, ADR-0009); Discovery-/Token-/JWKS-Dials durch SSRF-Guard; Client-Secret write-only nach ADMIN-KI-Muster; Rollen nur aus IntraCore-Membership, kein Auto-Provisioning; Fail-Closed ohne aktiven Provider ⇒ Button weg + Endpunkte 404; lokaler Argon2-Login unveraendert primaer | komplett 2026-09-09 | d4b04a0 (t_6e8e1a6c, PR #44 @ Produkt 355d55b/Head c47db30; ci-local --with-e2e EXIT 0 Evidence 20260909-164144, 18/18 Stufen inkl. e2e:oidc 28/28; Reviewer+Security APPROVED @ c47db30 — Security: 6 Checkpoints, 14/14 Negativlegs inkl. alg-Downgrade + SSRF-Verweigerung; QA GRUEN an echten Paketen, 6/6 Legs — Plattformgrenze WebKit-Handoff dokumentiert in ADR-0009 §7) |
| UI-REFRESH-1 Phase 1 (PO-'A' 09.09.): Tailwind v4 + shadcn-vue (reka-ui)-Primitive UEBER den bestehenden --ic-*-Tokens — Scope NUR Sidebar+Login; Koexistenz-Schicht ohne Preflight (source(none) + explizite @source-Zeilen auf die Migrationsflaeche), Theme-Bridge @theme inline auf var(--ic-*), data-ic-theme-Wechsel wirkt unveraendert; Altschicht (theme.css, AppButton/TextField) bleibt auf allen gefrorenen Flaeschen aktiv bis einer Phase-2-Migration; Belege: 26 Testids byte-identisch (Audit 14 Sidebar + 12 Login, keine Migration noetig), Vorher/Nachher-Screenshots 4/4 sha256-identisch + Geometrie 17/17 Controls ohne Befund, Bundle +3,19 kB gz selbst-gemessen (Reviewer; PR-Angabe +3,27 — Vite-Rundungstoleranz, Limit 60), Deps exakt tailwindcss/@tailwindcss/vite 4.3.3 + reka-ui 2.10.4 | komplett 2026-09-10 | 3310129 (t_6e87fabc, PR #47 @ Produkt cb4be94/Head f515b15; Binding-Gate ci-local --with-e2e EXIT 0, 8 e2e-Schrittsuiten 131/131 Steps (+ packaged-Build-Stufe ohne Steps, 18/18 Stufen gesamt), Evidence ci/evidence/20260910-025034, Lauf ueber inotify-Shim-Wrapper scripts/ci-local-e2e-gate.sh; Reviewer APPROVED @ f515b15 mit Execution-Lens selbst nachgebaut: Build, Testid-Audit, Screenshot-Recapture, gepacktes AT-SPI dark 8/8 + auth 7/7; QA t_f24171c9 Nutzerbrillen-Pass GRUEN 34/34 Schritte an zwei selbst gebauten Release-Binaries (base e38c859 vs. new f515b15) unter Xvfb+openbox+AT-SPI, Evidenz server/target/qa-t_f24171c9/) |
| UI-REFRESH-2 Phase 2 (PO-go 10.09. 'Mach 2'/'Ja'): Chat-Flaeche (ChatView/MarkdownAnswer) von scoped CSS auf Tailwind-Utilities/@utility ueber denselben --ic-Tokens migriert — Phase-1-Rezept, Button-Primitive wiederverwendet; ACs eigenverifiziert: 30 Chat-Testids maschinell alt==neu, 8/8 Vorher/Nachher-Screens PIXEL-IDENTICAL (hell+dark, empty/plain/rag/stream) + 110/110 Geometrie ohne Befund, DOMPurify-Wand unangetastet (Security-Browser-Probe), XSS-Negativlegs intact; Phase 3 (Knowledge-Flaeche) noch nicht angelegt — PO-Reihenfolge 'erst melden, dann nach Frage' | komplett 2026-09-10 | 28f57da (t_11f53ad9, PR #49 @ Produkt 83a9756/Head 42e8dd4; ci-local --with-e2e EXIT 0 Evidence 20260910-145537 18/18 Stufen, Reviewer APPROVED @ 42e8dd4 eigenverifiziert, Security t_fa5ade77 APPROVED alle 5 Checkpoints, QA t_b4a47f16 6/6 Legs an selbstgebauter Release-Binary) |
| OIDC-PFLEGE (PO-Karte 13.09.): nbf-Claim-Pruefung im ID-Token (OidcLoginService.validateClaims, dieselbe 60s-Leeway wie exp/iat, absent=gültig gemäss OIDC-Spec, fail-closed bei nicht-numerisch) + 6 adversarial Test-Legs; Doku-Pflege ROADMAP:72 OIDC-Häkchen (Ref d4b04a0) + ADR-0009 §4 | komplett 2026-09-13, gemergt 21.09. | 0fdbcf0 (t_d8fdaf51, PR #51 @ Produkt 885698f/Head daa74ce; ci-local --with-e2e EXIT 0 Evidence 20260913-111453; Reviewer APPROVED + Security-Gate t_dc5c86e1 APPROVED ohne Findings, je am finalen Head eigenverifiziert) |
| SERVER-PAKET (PO-Reihenfolge 14.11. Punkt 1) — IN ARBEIT auf Branch `feat/focused-goldberg-lfp1r0`, NICHT gemergt: pgvector-Dimension folgt `INTRACORE_EMBEDDING_DIM` bei leerem Index (PgVectorSchema, ADR-0010), Compose mit Ollama im Standard + `ollama-pull`-Job (qwen2.5:7b + bge-m3/1024), `compose.gpu.yml`, `deploy/install.sh`, Dockerfile-Fix (noble-User `ubuntu` belegte uid 1000 → Image-Build brach ab) | Teilbelege 14.11.: PgVectorSchemaTest + SearchStoreSelectionTest grün; echter Compose-Lauf (Docker) mit PG16+pgvector: Retype 64→1024 + `auto -> pgvector` + Health UP. OFFEN: Modell-Pull/echtes bge-m3 (Sandbox sperrt registry.ollama.ai), Upload+Suche bei 1024, ci-local-Gate, Reviewer/Security, Installation auf echter Kundenmaschine |
| GRUNDLUECKEN-SERVER (PO-Reihenfolge Punkt 3, Server-Teil) — auf Branch `feat/focused-goldberg-lfp1r0`, NICHT gemergt: DELETE Dokument (Uploader/OWNER), PATCH/DELETE Wissensbasis + Space + Organisation (OWNER, Kaskaden per SpaceDeletingEvent/OrgDeletingEvent ohne neue Paketzyklen), DELETE Mitglied (OWNER / Austritt, letzter OWNER 409), asynchrone Indexierung `INTRACORE_INDEXING_MODE=async` (PENDING/FAILED, V12, Prod-Compose async) + POST .../documents/{id}/reindex | nur kompiliert — Tests auf PO-Anweisung 14.11. ausgelassen. OFFEN: Tests/ci-local, Reviewer/Security, openapi.yaml-Nachtrag, Desktop-Bedienelemente (UI-Freeze, braucht PO-Wort), Paketzyklus admin<->gateway/chat (Umzug Provider-Domaene in eigenes Paket) |
| UI/UX-REDESIGN + BROWSER-FIRST (PO-Auftrag 14.11.: Redesign „Notion-inspiriert, eigenständig"; „auch für Browser, Browser first") — auf Branch `feat/focused-goldberg-lfp1r0`, NICHT gemergt. UI-FREEZE damit aufgehoben. ADR-0011 (Web-Bundle same-origin vom Server, Dockerfile-Node-Stufe). docs/design/REDESIGN-2026-11.md (Analyse, IA, Tokens). Umgesetzt: neue Tokens, Shell (Organisation/Arbeitsbereich-Umschalter, Chat · Wissen · Team · Administration), Wissen als Explorer (Tabelle, Klartext-Status, Upload Drag&Drop, Löschen/Umbenennen/Neu verarbeiten), Team (Org umbenennen/löschen, Mitglied entfernen, deutsche Rollen), Chat-Feinschliff | Typecheck (vue-tsc) grün; Browser-Sichtcheck per Playwright-Screenshots (hell, mobil). e2e-Suiten NICHT gelaufen und brauchen Anpassung (Start-Ansicht jetzt Chat, Org-Anlage unter Team, logout-button entfallen). OFFEN: Administration-Gruppierung, Login, Mobil-Navigation, Quellen-Sprung, CSP für Web-Auslieferung |

> **PO-AUSNAHME 14.11.2026:** Der PO hat den Squash-Merge dieses Branches nach `main` ausdrücklich
> angeordnet, OHNE dass die Gates aus AGENTS.md erfüllt waren: kein grüner vollständiger `ci-local`-Lauf
> auf dem finalen Head (der einzige Lauf war rot, die Ursachen wurden behoben und gezielt nachgetestet),
> keine Reviewer- und Security-Freigabe. Diese Gates sind auf `main` nachzuholen (Schritte 1–2 unten),
> bevor weitere Merges folgen.

### SCHRITT 5 begonnen (14.11.2026) — auf Wunsch des PO vor Abschluss der Pilotabnahme

Branch `feat/ds-datasources` (von main, 4b–4e übernommen): Verzeichnis (AD/LDAP) + Windows-Freigaben +
Linux-Ordner mit Rechte-Spiegelung und Einrichtungs-Assistent. Neue Abhängigkeit smbj 0.14.0 (Apache-2.0).
Migration V16. Nur Kompilieren/Typecheck geprüft. Prüfliste: `docs/tasks/DS-01-datasources.md`.
Nachgezogen am selben Tag: DS-5 Testfragen-Set (V17), Namen in der Rechte-Vorschau, Gruppen-Auffrischung
alle 15 min, DS-4 SharePoint Online (V18; PO-Entscheidung: Sites.Selected, Site-Gruppen → verbundene M365-Gruppe,
sonst gesperrt) inkl. Entra-Prinzipale beim OIDC-Login und `docs/howto/sharepoint.md`. Schritt 5 ist damit
als Code vollständig; offen sind ausschließlich Tests, Abnahme (Container-Fixtures, M365-Testtenant) und Security-Gate.

> **Übergabe:** `docs/HANDOFF-2026-11-14-pilot.md` (Reihenfolge, Risiken, Prompt, nächste 10 Schritte).

### CHAT-PRODUKTIVITÄT (14.11.2026) — PO-Auftrag, Code fertig, Abnahme offen

Branch `feat/chat-productivity` (enthält `feat/ds-datasources`), Migrationen V19–V20: Antwort-Export (Word/PDF/E-Mail),
Vorlagen je Arbeitsbereich/Organisation, globale Suche (Strg+K), Antworten aus mehreren Wissensbasen, Datei im Chat.
Nur Kompilieren/Typecheck geprüft. Prüfliste: `docs/tasks/CHAT-01-productivity.md`.

**Nachgezogen 14.11.:** Websuche (CHAT-02, V21, Administration → Websuche) und MCP-Server Stufe 1 (V22,
Administration → MCP-Server; PO-Freigabe wörtlich „mcp", siehe `docs/tasks/MCP-01-mcp-server.md`). Stufe 2
(Werkzeuge im Chat, Freigabe je Arbeitsbereich, Protokoll; V23) als Code umgesetzt, Abnahme offen.

### STAND 4d/4e (14.11.2026) — Code fertig, lokale Abnahme offen

- **4d** auf `feat/pilot-interface` (Head `454efed`): Team-Seite im Listenstil ergänzt. Prüfliste: `docs/tasks/PILOT-04-interface.md`.
- **4e** auf `feat/pilot-admin-ops` (von main, 4d per Merge übernommen): Daumen hoch/runter, Mitglied direkt
  hinzufügen mit Startpasswort + Pflicht-Passwortwechsel, Erste Schritte, Datensicherung in der Administration.
  Spec + Prüfliste: `docs/tasks/PILOT-05-admin-ops.md`. Migrationen V14, V15.
- In der Cloud nur Kompilieren/Typecheck geprüft — Tests, Build, Browser und echtes Backup laufen lokal.
- Danach: echte Pilotabnahme mit Kundendokumenten; erst dann Schritt 5 (ADR-0012).

### ÜBERGABE 14.11.2026 (Branch `feat/focused-goldberg-lfp1r0`, Head nach b751ada) — nächste Schritte

Stand: SERVER-PAKET, GRUNDLUECKEN-SERVER, BROWSER-FIRST (ADR-0011) und UI-Redesign v3 (Linear-inspiriert,
PO-Referenz) liegen auf dem Branch, NICHT gemergt, kein PR. Browser-e2e-Suiten an das Redesign angepasst und
lokal grün gelaufen (knowledge 11/11, chat 24/24, invite, admin, oidc, dark, mvp5). Ein `scripts/ci-local.sh`-Lauf
wurde gestartet, aber nicht abgeschlossen — es gibt dafür KEINEN gültigen Nachweis.

1. **CI-Gate:** `bash scripts/ci-local.sh --with-e2e` auf dem finalen Head komplett grün laufen lassen
   (Packaged-Suiten `auth`/`dark-packaged` brauchen `tauri build` + Xvfb; die suchen ggf. noch alte
   Bedienelemente — `logout-button`, `theme-toggle` als Button — und müssen wie die Browser-Suiten angepasst werden).
   Evidence unter `ci/evidence/<ts>/` committen.
2. **Reviewer- + Security-Gate** (Security nötig: neue DELETE/PATCH-Endpunkte, Org-Löschkaskade, async Indexing,
   Web-Auslieferung same-origin, Dockerfile-Node-Stufe). Danach Draft-PR und Merge nach AGENTS.md-Regeln.
3. **UI-Redesign Rest:** Team-, Administration- und Login-Seite im v3-Stil (Listen mit Status-Ringen wie Wissen);
   Mobil-Navigation (Sidebar als einblendbares Menü); Chat-Wissensbasis-Wahl in die Eingabekarte.
4. **Quellen-Vorschau:** Server-Endpunkt für Dokumentvorschau + Sprung zur zitierten Stelle (Alleinstellungsmerkmal).
5. **Echte Installation:** `deploy/install.sh` auf einer Maschine mit Internet (Modelle bge-m3 + qwen2.5:7b ziehen,
   Upload + Suche bei 1024 Dimensionen prüfen). In der Cloud-Sandbox waren Modell-Registries gesperrt.
6. **Technik:** CSP für die Web-Auslieferung; Paketzyklus admin↔gateway/chat (Provider-Domäne in eigenes Paket);
   `contracts/openapi.yaml` um die neuen Endpunkte ergänzen; ci/evidence-Größe.
7. **PO-Entscheidung 14.11.2026 (Chat, Wortlaut):** auf die Frage nach schriftlicher Freigabe von
   „Fileserver/SMB- und SharePoint-Anbindung mit AD-Rechte-Spiegelung" antwortete der PO
   „ja und ldap auch linux biite mitdbedenken". Freigegeben ist damit NUR der Bereich **DS — Datenquellen**
   (SMB, Linux-Verzeichnisse/NFS, SharePoint; Rechte aus AD, generischem LDAP, Entra) gemäß ADR-0012 —
   NICHT die übrigen M5–M9-Ideen (Agents/MCP/Actions bleiben unfreigegeben). Windows-MSI/Signing seit ADR-0011 optional.
8. **CI-Befund 14.11.:** erster ci-local-Lauf rot (Server-Chunk 2: DocumentServiceTest NPE durch neue
   Indexing-Queue, FlywayBaselineMigrationTest zählte V12 nicht) — beides behoben und gezielt grün; der
   VOLLSTÄNDIGE Gate-Lauf auf dem finalen Head steht noch aus (Schritt 1).

Produkt-Code auf main = vollständiger Core-MVP: Login → Org → Space → KB →
Dokument (inkl. PDF/DOCX) → RAG-Suche mit Citations → Chat mit SSE-Streaming.

## NAECHSTE SCHRITTE (fixede PO-Reihenfolge, t_3b354559 §3)

**Priorität seit 21.11.2026:** [Tool-Use-Plan](TOOL_USE_PLAN.md); TU-01/TU-02 sind gemergt, weiter mit TU-03a (docs/tasks/TU-03a-read-loop.md). Die folgenden älteren Reihenfolgen sind historischer Kontext; offene Sicherheits- und Releasepflichten bleiben bestehen.

1. ~~UI-POLISH-1 `t_596e3195`~~ KOMPLETT 2026-09-08 (10d5413, PR #32). **UI-FREEZE
   gilt weiter fuer ALLE anderen Flaechen (Wissen, Chat, Admin, Dokumente, Session):
   keine neuen UI-Flaechen, keine Polish-Tasks — nur echte UX-/Rendering-Bugs
   (PO-Regel 06.09.). Ausnahme 08.09.: ADMIN-KI-Flaeche wurde per PO-TASK
   ausdruecklich freigegeben (User-UI blieb unveraendert, nur additive Panels).
   Weitere Tauungen 09.09.: CHAT-POLISH (nur Chat-Panel, 82ebee7) und DARK-FS
   (Dark Mode + Full-Screen, PO-Instruktion 09.09.) — DARK-FS ist komplett und
   als df270c6 gemergt. UI-REFRESH-1 Phase 1 (PO-'A' 09.09.) war die dritte
   Tauung — NUR Sidebar+Login, gemergt 10.09. als 3310129. UI-REFRESH-2 Phase 2
   (PO-go 10.09. 'Mach 2') vierte Tauung — NUR Chat-Flaeche, pixel-identisch
   migriert, gemergt 10.09. als 28f57da (Statuszeile oben). Alles andere bleibt
   eingefroren; eine UI-REFRESH-Phase-3-Karte (Knowledge-Flaeche) ist NOCH NICHT
   angelegt und braucht zuerst das PO-Wort.**
2. Operator-Schritt AGENTS.md: ERFÜLLT 2026-09-07 (main@8043355, Grep=0).
3. ~~Deploy-Bundle~~ KOMPLETT 2026-09-08 (fefe61d, PR #34). Audit-Top-5 damit
   abgearbeitet (Parser ✅ CSRF/Invites ✅ lokales CI ✅ UI-Polish ✅ Deploy ✅).
4. **PO-Sequenz 09.09. (Board-Wahrheit, t_52b043aa-Kommentare + Folge-Karten):**
   [1] RELEASE-GATE (docs/RELEASE_CHECKLIST.md): Linux-Anteile erledigt 09.09.
   (a055642, Statuszeile oben). AUSSTEHEND und nicht erledigt: echter `compose up`
   auf einer Docker-Box (diese Box: nested rootless, Image-Extraktion blockiert —
   Beweis ci/evidence/RELEASE-GATE1-2026-09-09/g3-podman-pull-probe.log),
   Windows/macOS-Release-Builds auf PO-Build-Box (Achtung: tauri.conf.json
   bundle.targets=['deb'] — für Win/mac anpassen bzw. gezielt bauen), Code-Signing
   (Win) / Notarisation (mac) = PO-Punkt, Gate 5 (PO-Freigabe, Tag, Schnitt) =
   PO-only. Kleine technische Probleme im weiteren Gate-Durchlauf sind autonom
   durch den Developer fixbar (PO-Freigabe 09.09.), grosse nur mit PO.
   [2] ~~OIDC-M2-Tail~~ KOMPLETT 09.09. (Merge d4b04a0, PR #44 — Statuszeile
   oben). PO-Sequenz 09.09. Schritt 2 damit erledigt; Reviewer-, Security- und
   QA-Gate waren vor Merge gruen.
   Migration-Runbook (Dev-H2 -> PostgreSQL/pgvector auf Server): 'bald, nicht
   heute'. Objektstorage und Windows-Installer-Signing sind freigegeben als
   NICHT-Blocker (zur Wahl spaeter).
   UI-REFRESH (Tailwind + shadcn-vue ueber bestehenden --ic-*-Tokens, PO-Entscheid
   09.09. auf t_52b043aa): Phase 1 (Sidebar+Login) KOMPLETT — gemergt 10.09. als
   3310129 (PR #47, Statuszeile oben; Testid-Migration-AC erfuellt: 26/26 identisch,
   0 Suiten-Aenderungen). Phase 2 (Chat-Flaeche) KOMPLETT — gemergt 10.09. als
   28f57da (PR #49, Statuszeile oben; pixel-identisch, 30/30 Testids). Phase 3
   (Knowledge-Flaeche) ist NOCH NICHT angelegt — kommt erst als eigene
   PO-freigegebene Karte; nichts davon 'laeuft'.

## PO-ENTSCHEIDE (verbindlich, mit Datum + Anker)

- **04.12.2026, Chat — TU-07e2 Entwurf und Fix-PR („mach beides wie es am besten ist“):** Der PO gibt den Entwurf von TU-07e2 (Bauweise und Testplan, PR #55) mit den vorgeschlagenen Standardwerten frei: 16 Slots zu 2 GiB, je Person 2 Volumes und 1 aktive Umgebung, je Org 4 Volumes, Gesamtfrist 10 Minuten Modellzeit je Frage, `write_file` 200 000 Zeichen als serverseitige Obergrenze. Der Bug „Werkzeugdaten bleiben nach Bereichs-/Org-Löschung“ wird nach der Empfehlung als eigener Fix-PR (#57) vor Phase 2 behoben. Keine Gate-Ausnahme.
- **03.12.2026, Chat — TU-07e2 Open Terminal („Paketquellen optional“, „Je Chat, befristet“):** Die Umgebung hat standardmäßig kein Netz; Paketquellen wie PyPI kann nur das Deployment über das Relay aus TU-06f als exakte Hosts freigeben, mit dem Restrisiko eines Abflusses an genau diese Hosts. Eine Umgebung je Chat; der Container stoppt nach 15 Minuten Leerlauf, die Dateien bleiben mit Kontingent bis zu 7 Tage nach der letzten Nutzung oder bis zur Löschung des Chats. Beide Optionen waren die Empfehlung. Keine Gate-Ausnahme.
- **03.12.2026, Chat — Merge TU-07e1 („Kleinigkeiten fixen, mergen“):** Nach Re-Review (Code + Security APPROVED WITH COMMENTS) die nicht blockierenden Punkte ohne neue Review-Runde beheben und PR #52 mergen. Keine Gate-Ausnahme.
- **02.12.2026, Chat — TU-07e Code Interpreter:** Auf drei Fragen mit Empfehlung wählt der PO: Ausführung „Im Client (Pyodide)“ (Empfehlung war Server-Container), Freigabe „Nur Org-Schalter“ ohne Einzelbestätigung, Umfang „Gleich mit Open Terminal“. Umsetzung als TU-07e1 (Pyodide), TU-07e2 (Open Terminal im Server-Container) und TU-07e3 (Oberfläche). Keine Gate-Ausnahme.
- **02.12.2026, Chat — Texte kurz, nur unter PO-Namen; Merge TU-07a/b/d („Ja, mergen“):** Commits nur im Namen des PO, ohne Co-Autor-Zeilen; Commit-, PR- und Merge-Texte kurz und knapp. PR #49 nach Re-Review gemergt. Keine Gate-Ausnahme.
- **30.11.2026, Chat — SSRF-Härtung gebündelt („mach a“), schneller arbeiten:** Die Sonderbereiche in `SsrfGuard` werden nicht als eigener PR vorgezogen, sondern mit dem nächsten PR behoben, der die SSRF-Regel berührt, spätestens vor Beta. Weiter mit TU-07. Der PO verlangt zügigeres Arbeiten; Commits und Merges laufen nur unter seinem Namen. Keine Gate-Ausnahme.
- **29.11.2026, Chat — TU-06f Restrisiko und Ort der Freigaben („Ja, beide A“):** Datenabfluss an ein freigegebenes Ziel und Domain Fronting werden ohne TLS-Aufbruch als Restrisiko akzeptiert und begrenzt (nur exakte Hosts, SNI-Pflicht, Byte- und Zeitgrenzen, Protokoll je Verbindung, Hinweis im Deployment-Handbuch). Netzfreigaben stehen nur in der Worker-Deklaration des Deployments, nicht in der Admin-Oberfläche. Keine Gate-Ausnahme.
- **29.11.2026, Chat — Start TU-06f, Rollen getauscht:** Der PO beauftragt den Start der Relay-Aufgabe; Implementierung und unabhängige Prüfung (Code + Security) wechseln die Rollen gegenüber TU-06c und bleiben getrennt. Keine Gate-Ausnahme.
- **28.11.2026, Chat — TU-06c ohne Netz, B14-Schutzziel:** Nach der Vorabprüfung des Entwurfs: TU-06c zuerst vollständig ohne Netzzugriff für die Worker (`network=none`). B5 und das Relay folgen als eigene Klasse-A-Aufgabe. Die Auflagen der Vorabprüfung (rootless Startdienst, stdio-Verbindung, Obergrenzen für Worker, Aufräumen nach Abstürzen) gehen in den Entwurf. B14: Soll eine kopierte Sitzungs-ID mit gültigem Bridge-Token abgewiesen werden, braucht es eine zusätzliche Bindung; das Schutzziel wird vor der Umsetzung festgehalten. Texte auf GitHub und in der Projektdoku nennen keine Agenten. Keine Gate-Ausnahme.

- **27.11.2026, Chat — OAuth-Ablauf und stdio-Bridge nach Prüfrunde 1 (TU-06):** Auf die Rückfrage zu Review-Befund 1 (Blocker: weitergegebener Anmeldelink bindet fremdes Konto) wählt der PO „Wie OIDC-Login (Empfohlen)“: Anmeldung im App-Fenster, Rückkehr mit Einmal-Code nur für die startende Sitzung, keine neue Abhängigkeit; [TU-06e](tasks/TU-06e-desktop-system-browser.md) entfällt damit. Auf Befund 8 (Major: Bridge-Isolation) wählt er „Aus #39 herausnehmen (Empfohlen)“: TU-06c wird zurückgenommen und als eigene Aufgabe [TU-06c](tasks/TU-06c-isolated-stdio-bridge.md) mit Nachweis im echten Container neu gebaut, nach TU-06 und vor TU-07. Keine Gate-Ausnahme.

- **27.11.2026, Chat — Systembrowser in der Desktop-App (TU-06b), überholt durch den Eintrag oben:** Auf die Optionen „eigener PR nach #39“ / „noch in #39“ / „weglassen“ wählt der PO „Eigener PR nach #39“. TU-06 (PR #39) bleibt ohne neue Abhängigkeit; `tauri-plugin-opener` (nur `https://*`) folgt als eigene Klasse-A-Aufgabe [TU-06e](tasks/TU-06e-desktop-system-browser.md) nach dem Merge von TU-06, vor TU-07. Keine Gate-Ausnahme.

- **27.11.2026, Chat — Rollen ab TU-06c: Implementierung und unabhängige Prüfung (Code + Security) durch getrennte Agenten, Rollen wie zuletzt getauscht.**

- **21.11.2026, Chat — Rollentausch für TU-03a:** PO tauscht die Rollen: Implementierung und unabhängiges Code-/Security-Review, anschließend „okay dann starte“. Eigener Worktree/Branch und finale Linux-CI bleiben Pflicht; kein Selbst-Approve oder Merge durch den Entwickler. Keine sonstige Gate-, Budget-, Release- oder Deployment-Ausnahme.

- **21.11.2026, Chat — Tool Use als nächste Arbeitspriorität:** PO fordert mindestens den Tool-Use-Umfang von Open WebUI und beauftragt, den vorgeschlagenen Plan für die nächsten Tage fest zu verankern. Reihenfolge, Umfang und Grenzen: [TOOL_USE_PLAN.md](TOOL_USE_PLAN.md). Erste Aufgabe TU-01; eine aktive Implementierung. Keine pauschale Freigabe aller M5–M9-Visionen, keine Gate-/Provider-/Budget-Ausnahme, kein Release/Deployment.

- **18.11.2026, Chat „Angemeldet bleiben ergänzen“:** PO beauftragt Checkbox und Entfernung der 30-Minuten-Abmeldung, erlaubt einen zusätzlichen Agenten für diesen Auftrag und ausdrücklich Merge nach main. Angebot, den letzten nativen Check zu überspringen, wurde nicht benötigt: er war vor Abbruch grün fertig. Keine generelle Aufhebung der CI-/Review-Regeln. Umsetzung und Nachweise in PR #80.

- **18.11.2026, Chat – Merge PR #82:** PO weist nach dem Hinweis, dass Linux-CI und Reviewer/Security fehlen, an: „merge du“. Einmalige Ausnahme nur für PR #82; Gates sind damit nicht bestanden und werden nachgeholt.
- **18.11.2026, Chat – Vollständige Umbenennung:** Auf die Rückfrage, ob die technischen Kennungen trotz PR #78 ebenfalls umbenannt werden sollen (Option „Komplett“ mit Hinweis auf neue App-Kennung und Migrationsbedarf), antwortet der Inhaber „Ja ich will jetzt doch alles ändern“. Ersetzt den Satz „Technische Kennungen bleiben“ aus dem Eintrag zu PR #78; datentragende Namen bleiben laut ADR-0013.
- **18.11.2026, Chat – Produktname Keplura:** Nach der Beschreibung von PR #78 bestätigt der Inhaber „In Keplura passt durchuhren“. Auftrag zur Fertigstellung der Umbenennung; keine Ausnahme vom lokalen CI-Gate, kein Release/Deployment und keine Umbenennung des GitHub-Repositorys. Technische Kennungen bleiben zur Kompatibilität erhalten.

- **16.11.2026, Chat – einmalige Merge-Ausnahme PR #73, #74, #76:** Inhaber: „merge jetzt alles in main und lösche die branches ohne ci überspringe das jetzt“. Gemergt ohne unabhängige Reviewer-/Security-Prüfung (alle drei Klasse A) und ohne abschließenden `ci-local`-Lauf: #73 (Klartext-Gründe für gesperrte Linux-Dateien; letzter grüner Lauf `ci/evidence/PR73-20261116-170607/`), #74 (Rechte-Nachweis „Zugriff prüfen“; grüner Lauf `ci/evidence/ACCESS-01-20261116-172702/`), #76 (gehärteter Installer und Abnahmelauf; nur gezielte Tests: Installer 7/7, Abnahmeskript 5/5). Keine dauerhafte Regeländerung; die Prüfungen gelten als NICHT bestanden und sind nachzuholen, ebenso F-1 aus #70. Danach alle Branches außer `main` gelöscht; Review-Nachweise als Tags `evidence/security-fixes` und `evidence/source-freshness` erhalten.

- **16.11.2026, Chat – schlanke Prüfung:** Inhaber: „wir testen einfach zu viel“, auf den Vorschlag (CI einmal pro PR am Ende, keine Wiederholung nach konfliktfreiem Angleichen, keine Demos ohne Auftrag, Nicht-root-CI-Umgebung, unabhängige Prüfung bei Klasse A bleibt): „Ja mache das und veranker das im Projekt“. Verankert in AGENTS.md § „Lean verification“ (gilt für alle Agenten ) und docs/development.md „Local CI gate“.

- **16.11.2026, Chat – Merge PR #70 (XLSX/PPTX) mit eingeschränkter Unabhängigkeit:** Produktcode unabhängig im Review geprüft und freigegeben, `ci-local` grün auf `4274859` (520 Tests, Evidence `ci/evidence/PR70-20261116-163931/`). Die Review-Korrektur F-1 (Hyperlinks erlaubt, andere externe OPC-Ziele weiter abgelehnt, `dbaa5ea`) stammt vom Prüfer selbst und ist nicht unabhängig geprüft. Auf die Frage „Jetzt mergen“ oder „Auf das Review warten“ wählte der Inhaber „Jetzt mergen“. Offen: nachträgliche unabhängige Prüfung von F-1 (zusammen mit PR #73).
- **16.11.2026, Chat – NFS-Ordner vorerst gesperrt:** Nach Security-Befund S-3 (PR #71, hoch) liest PR #72 Linux-Ordner nur noch über lokale Dateisysteme ohne erweiterte ACL; NFS/CIFS/ZFS und Dateien mit erweiterter ACL bleiben fail-closed gesperrt. Auf die Empfehlung „Sperre akzeptieren, NFS später“ antwortete der Inhaber „okay fange an“. Bedingung: Admins sehen den Grund im Klartext (Folge-PR `feat/local-reader-reasons`). Sichere NFSv4-ACL-Auswertung erst auf Kundenbedarf als eigene Aufgabe. Windows-Freigaben (SMB) nicht betroffen.

- **15.11.2026, Chat – einmalige Merge-Ausnahme RISK-01 + OCR-01:** Der Inhaber: „mach den merge ohne nochmal zu testen“, auf Rückfrage „Beide“. Freigabe für die Branches `feat/oversharing-check` und `feat/ocr-scans` ohne Reviewer-/Security-/QA-Gate (beide Klasse A) und für OCR ohne erneuten `ci-local`-Lauf nach der Upload-Zeitlimit-Korrektur (letzter grüner Lauf: `ci/evidence/OCR-01-20261115-195447/`; RISK-01 grün auf dem finalen Code: `ci/evidence/RISK-01-20261115-193029/`). Keine dauerhafte Regeländerung; die Prüfungen gelten als NICHT bestanden und bleiben offen.

- **15.11.2026, Chat – risikobasierte Prüftiefe:** Auf den Vorschlag „Rechte, Security, Login, Datenquellen: CI grün plus unabhängige Prüfung; alles andere: CI grün plus kurzer Blick vom PO, dann mergen“ antwortete der Inhaber „Ja“. Klassen A (vertrauenskritisch, volle Gates) und B (Rest: `ci-local` grün + kurzer PO-Blick) sind in AGENTS.md § Hard prohibitions festgelegt; im Zweifel Klasse A. Lokales CI bleibt für jeden PR Pflicht. Ziel laut Inhaber: weniger Prüfrunden, mehr Features; kleine PRs zügig mergen.

- **15.11.2026, Chat / PR #64 – einmalige Merge-Ausnahme:** Der Inhaber beauftragte „push auf main“ und wählte anschließend ausdrücklich Option **2**: „Ausdrücklich eine einmalige Ausnahme von den fehlenden CI-/Review-Gates erteilen und den Gesamtstand übernehmen.“ Freigabe gilt für den konkret vorbereiteten Gesamtstand `a379c95` und dessen rein dokumentarischen Merge-Nachtrag. Übernahme auf `main@a6ae561` verifiziert. Kein grünes CI/Review behauptet, keine dauerhafte Regeländerung, keine Branch-Protection-Änderung, kein Release/Deployment. Offene Produktbefunde bleiben offen.


- Design: 'Soft Structure · Apple Refined' ist verbindlich, kein Redesign.
  (2026-09-05, docs/DESIGN.md, 450fb9f; bekräftigt 06.09. in t_596e3195)
- UI2-Chatspec: presentation-only, durfte M4 nicht vorziehen — erfüllt (M4b ist
  real gemergt). (PO 06.09., t_3b354559 §4)
- UI-Einfrieren nach UI-POLISH-1. (2026-09-06, t_596e3195 HARTE REGEL)
- Provider: Ollama, vLLM und gehostete OpenAI-kompatible APIs sind alle drei
  first-class; Produktions-Backend-Wahl bleibt PO-Entscheid.
  (2026-09-06, f726cc0/M4c t_38dd77a9, README "Current state")
- CI-Gate: lokales `scripts/ci-local.sh` ersetzt GitHub Actions als Merge-Pflicht;
  Actions = optionale Evidenz, Billing blockiert nie; Windows/macOS = Release-Gate,
  kein Per-PR-Gate. (PO-Entscheid 2026-09-06, t_71473c70, main@7e662f5,
  docs/development.md "Local CI gate (verbindlich)")
- Autonomie vor Eskalation: nicht blockieren bei Infra/Billing/wiederholbaren
  Fehlern; eskalieren nur bei Scope/Architektur/Geld/Irreversibel/Sicherheit.
  (PO 06.09., t_3b354559 §4)
- Kein zweiter Dev. (PO, geschlossen, t_3b354559 §4)
- M5–M9 (Connect/Connector/Integrations/Automation/Ecosystem): IDEA / NOT
  APPROVED — nichts davon darf ohne explizite PO-Freigabe gestartet, zerlegt
  oder getaskt werden. (PO-Direktive 2026-09-04, 521b71b, docs/ROADMAP.md)
- Merge/Release/Deploy: Auto-Squash-Merge nur durch Orchestrator `default` bei
  grüner Gate-Matrix auf finalem SHA; Release/Deploy/Force-Push PO-only.
  (AGENTS.md § Hard prohibitions + t_71473c70-Umschreibung)
- Open Source: Produktrepo `marcello-conocchia/Keplura` wird für eine spätere
  Veröffentlichung vorbereitet; Sichtbarkeit, Releases und Veröffentlichung nur
  nach ausdrücklicher PO-Freigabe. `keplura-web`/`keplura-website` bleiben privat
  und proprietär, kein Website-Code/-Design/-Asset ins Produktrepo. Software
  kostenlos ohne Paywall; kostenpflichtig nur optionale Dienstleistungen.
  (PO-Auftrag OPEN-SOURCE-01, 20.11.2026, PR #93)
- Lizenz: **Apache-2.0**. (PO, Chat 20.11.2026: „Apache-2.0“, PR #93)
- Öffentliches Repo mit sauberem Start: bisheriges privates Repo wird
  `marcello-conocchia/Keplura-intern` (Archiv), neues Repo
  `marcello-conocchia/Keplura`, Inhaber bleibt Owner/Maintainer;
  **Weiterentwicklung im neuen öffentlichen Repo**. Sicherheitsmeldungen nur
  über GitHub (keine E-Mail im Repo). Name „Keplura“ laut PO frei. App-Icon vom
  Website-Favicon — ausdrückliche Ausnahme von „keine Website-Assets“, nur für
  dieses Zeichen. (PO, Chat 20.11.2026; Plan `docs/OPEN_SOURCE_READINESS.md` §8–§9)
- PR #93 einmalig ohne vollen `ci-local.sh`-Lauf, Schnellprüfung der
  Build-Metadaten genügt (PO, Chat 20.11.2026: „Ja genau“). Keine generelle
  Änderung von Gate 1.

## BEKANNTE BLOCKER / GRENZEN

- Öffentliches Repo: Branch-Schutz für `main` noch nicht gesetzt (PO-Einstellung,
  `docs/OPEN_SOURCE_READINESS.md` §9). Nie aus einem Klon von `Keplura-intern`
  in dieses Repo pushen — die alte Historie darf hier nicht landen.

- Kein Produktblocker offen (Stand 10.09., verifiziert gegen offene Karten-Lane).
  Pflege-Watch-Items UI-REFRESH-1 (nicht-blockierend, aus Review t_6e87fabc +
  QA t_f24171c9): [a] Host fs.inotify.max_user_instances (derzeit 128, erschoepft)
  ist operatorseitig zu erhoehen — dann ist der Gate-Shim (ci/shims/no-inotify.c +
  scripts/ci-local-e2e-gate.sh) entbehrlich; bis dahin laeuft das bindende Gate auf
  diesem Host nur ueber den Wrapper. [b] ui/Label.vue ist in Phase 1 unbenutzt
  (Input.vue nutzt reka-ui Label direkt) — fuer Phase-2-Flaechen behalten, bewusst
  committet (Doku-Kommentar in der Datei). [c] .navidle/.navact sind generische
  Utility-Namen und damit moegliche Phase-2-Kollisionsquelle; die
  Konventionsregel (nie zwei Utilities fuer dieselbe Eigenschaft am selben Element,
  Zustands-Paare exclusiv) ist in desktop/src/styles/tailwind.css dokumentiert.
  [d] QA-Beobachtung nicht-blockierend: Kontrast des .env-Vorlagen-Buttons im
  dunklen Admin ~1.1-1.35 — Vor-Phase-1-Erbe (AdminPanel.vue byte-identisch base
  vs. new), gefrorene Flaeche; Kandidat fuer eine Kontrast-Karte in einer
  spaeteren PO-freigegebenen Phase-2-Runde, hier NICHT angelegt.
- GitHub-Billing: Actions können rot sein — blockiert nichts mehr (siehe CI-Gate-
  Entscheid oben; Bindung liegt bei ci-local-Evidenz unter ci/evidence/).
- Host: 2 CPU / 2048 pids → Server-Tests laufen nur im chunked Surefire-Modus von
  ci-local.sh (scripts/ci-local.sh Header, M4c-Diagnose); RAM knapp (QA-Apps >1 GB);
  .git/objects-Ownership-Drift nach Container-Recreation: Chown-Kur auf
  t_3b354559 §3 dokumentiert.
- OpenAPI-Contract: 23 Pfade in contracts/openapi.yaml@7e662f5 — am 07.09. gegen
  alle Server-Controller gemappt: pfad-level vollständig synchron (die "18 Pfade /
  28 Mappings"-Lücke aus der Kartennotiz 06.09. existiert nicht mehr; Zählung war
  Roh-Grep über Klassen-+Methoden-Prefixe). Offene Qualität: Contract wird nicht
  automatisch gegen Code geprüft (kein CI-Konsistenz-Check) — Kandidat für eine
  Folgekarte, kein Blocker.
- ~~OIDC (auth code + PKCE) als zweiter Login-Pfad~~ KOMPLETT 09.09. (PO-Sequenz
  Schritt 2) — Merge d4b04a0 (PR #44, alle Gates gruen; Statuszeile oben).
  (ADR-0002-slot gefuellt durch ADR-0009; ROADMAP M2-Tail-Haekchen "Login via
  OIDC" gesetzt 13.09. — Doku-Pflicht der ROADMAP-Pflegekarte erledigt.)
  Pflege-Watch-Items (nicht-blockierend, Folgekarte wert):
  ~~nbf-Claim-Pruefung ID-Token ergaenzen oder in ADR-0009 festhalten~~
  ERLEDIGT 13.09. (t_d8fdaf51: nbf-Pruefung mit derselben 60s-Leeway
  implementiert, optionaler Claim — absent bleibt gueltig; ADR-0009 §4
  nachgezogen; adversarial Legs in OidcLoginFlowIntegrationTest); optionaler
  Swap des Self-JWS-Verifiers -> nimbus-jose-jwt (ADR-0009 §4 autorisiert als
  kuenftige Vereinfachung); Deep-Link-Handoff-Manuelltest in GUI-DE wenn
  verfuegbar (Plattformgrenze WebKit, ADR-0009 §7).
- Objekt-Storage-Entscheidung offen, bevor Dateien den lokalen Disk sprengen
  (Richtung self-hosted, nicht SaaS — docs/ROADMAP.md M3-Hinweis); laut PO 09.09.
  kein Blocker fuer das naechste Release.
- Migration-Runbook Dev-H2 -> PostgreSQL/pgvector auf echtem Server: offen, laut
  PO 09.09. 'bald, nicht heute'.
- Deploy/Backup/Secrets/Monitoring/Signing fuer echte Kundenumgebungen: gebuendelt
  im DEPLOY-BUNDLE (fefe61d); Windows-Installer-Signing laut PO 09.09. kein
  Blocker. Rest = Release-Gate-Durchlauf (siehe NAECHSTE SCHRITTE).
- RBAC über OWNER/MEMBER hinaus und Self-Service-Registration: offen, braucht
  PO-Scope (ROADMAP M2-Tail). Registration wartete auf OIDC — OIDC ist seit
  09.09. komplett (d4b04a0), Registration ist damit entblockt, bleibt aber
  OFFEN und braucht eine eigene PO-Scope-Karte (NICHT fertig).

## REKONSTRUIERBARKEITS-SELBSTTEST (4 Fragen eines frischen Workers)

1. Was fertig ist? → STATUS-Tabelle oben, jede Zeile mit Commit/PR/Karten-Anker;
   Gegenprüfung: `git log --oneline origin/main` + gemergte PRs #1–#49.
2. Was kommt als Nächstes? → NAECHSTE SCHRITTE oben mit Karten-IDs; Gegenprüfung:
   Kanban `intracore` (RELEASE-GATE-1-Lane t_feb55c4f + Review + QA t_c9c1c20d
   done; OIDC t_6e8e1a6c done, gemergt als d4b04a0; UI-REFRESH-1-Lane t_6e87fabc
   + Review + QA t_f24171c9 done, gemergt als 3310129; UI-REFRESH-2-Lane
   t_11f53ad9 + Security t_fa5ade77 + QA t_b4a47f16 done, gemergt als 28f57da)
   + Abhängigkeitskanten.
3. Welche PO-Entscheidungen gelten? → PO-ENTSCHEIDE oben, je mit Datum + Anker.
4. Welche Blocker bestehen? → BLOCKER/GRENZEN oben; Gegenprüfung: offene Karten-
   Kommentare + `kanban_show` auf der aktuellen Orchestrier-Karte.

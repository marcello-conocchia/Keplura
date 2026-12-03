# Tool Use — verbindlicher Arbeitsplan

## Auftrag und Priorität

PO-Beschluss vom **21.11.2026 im Chat**: Keplura soll mindestens den Tool-Use-Umfang von Open WebUI erhalten. Der besprochene Plan wird als **Arbeitsziel für die nächsten Tage** verankert, bis der PO die Priorität ändert. Kein Versprechen, den gesamten Umfang innerhalb weniger Tage fertigzustellen.

Diese Reihenfolge ersetzt ältere allgemeine Angaben zur nächsten UI-/Roadmap-Arbeit. Offene Sicherheitsbefunde bleiben offen; notwendige Sicherheitskorrekturen dürfen vorgezogen werden. Ziel ist funktionale Gleichwertigkeit mit Kepluras serverseitiger Rechteprüfung und Mandantentrennung, keine Übernahme des Open-WebUI-Stacks. Vergleichsstand: 21.11.2026; spätere Funktionen des Vergleichsprodukts erweitern den Auftrag nicht automatisch.

## Verbindliche Reihenfolge

**TU-01 bis TU-06 sind abgeschlossen und auf main (TU-05a: PR #36; TU-05b–d: PR #37; TU-06: PR #39, 28.11.2026; TU-06c: PR #43, 29.11.2026; [TU-06f](tasks/TU-06f-stdio-egress-relay.md): PR #46, 30.11.2026; Nachweise in PROJECT_STATE.md). TU-07a, b und d sind abgeschlossen ([Spec](tasks/TU-07a-b-d-chats-memory-tasks.md), PR #49, 02.12.2026). [TU-07e1](tasks/TU-07e1-client-code-interpreter.md) ist abgeschlossen (PR #52, 03.12.2026). Nächster Schritt: [TU-07e2](tasks/TU-07e2-open-terminal.md) (Open Terminal, PO 03.12.2026). Die Lücke für Sonderbereiche in `SsrfGuard.publicRouteAllowed` geht mit dem nächsten PR, der die SSRF-Regel berührt, spätestens vor Beta (PO 30.11.2026: „mach a“).** Genau eine aktive Implementierungsaufgabe. Größere Schritte werden in kleine PRs zerlegt; nur die unmittelbar nächste Aufgabe wird konkret angelegt.

**Ausnahme (PO-Entscheidung 25.11.2026, Chat: „ja opption 1“):** Zusammengehörige Teilschritte desselben TU-Schritts dürfen auf PO-Anweisung in **einem PR mit getrennten Commits je Teilschritt** umgesetzt werden: eine gemeinsame Spec, ein CI-Lauf am Ende, eine Review-Runde (Klasse A weiterhin unabhängig). Erstmals angewendet auf TU-05b–d. Ohne ausdrückliche PO-Anweisung gilt weiter die Zerlegung in kleine PRs.

| Schritt | Umfang | Abnahmeziel |
| --- | --- | --- |
| TU-01 | Gemeinsame Tool-Schnittstelle; MCP zuerst als Adapter. Argumentprüfung, Rechteprüfung, Risikoklassen, Limits und Audit zentralisieren. | Bestehende MCP-Tools laufen über den gemeinsamen kontrollierten Weg. Unklassifizierte Tools bleiben gesperrt. |
| TU-02 | Aufrufkarten mit Status, Eingaben und Ergebnis; konkrete Aktionen erlauben/ablehnen. | Zustimmung bindet Nutzer, Werkzeug und Argumente; ohne nötige Bestätigung kein Aufruf. Sensible Inhalte bleiben geschützt. |
| TU-03 | Mehrstufige Ausführung, Gesamtlimits, Abbruch und Schutz vor doppelten Schreibaktionen. | Suchen → Lesen → Nachsuchen → Antwort funktioniert; Ergebnisse erweitern weder Rechte noch Freigaben. |
| TU-04 | Wissenssuche, Dokumentstellen lesen, Anhänge auflisten/durchsuchen/lesen, Websuche und Webseitenabruf als Tools. | Eigenständige Nachrecherche mit Zitaten; Rechteprüfung bei jedem Dokumentzugriff und SSRF-Schutz beim Webseitenabruf. |
| TU-05 | Tool-Auswahl je Chat, Modellvorgaben, Tool-Suche bei großen Katalogen und strukturierte Rückfragen. | Nur erlaubte Tools auswählbar; Auswahl erweitert keine Rechte. Rückfragen unterbrechen einen Ablauf und erlauben seine Fortsetzung. |
| TU-06 | OpenAPI-Adapter, persönliche OAuth-Verbindungen, isolierter MCP-stdio-Adapter sowie Bild- und Dateiergebnisse. | Weitere Anbindungen ohne individuelle Änderungen am Kern; Zugangsdaten außerhalb des Modellkontexts und sichere Ergebnisdarstellung. |
| TU-07 | Eingebaute Fähigkeiten einzeln ergänzen: Code Interpreter, Bildgenerierung/-bearbeitung, Gedächtnis, Chat-Suche, Notizen, Aufgaben, Kalender, Automationen/Timer, Benachrichtigungen, Skills, Unteragenten und interaktive Visualisierungen. Eigene Tools mit Verwaltung und Versionierung. | Jede Fähigkeit hat eine eigene kleine Aufgabe, Berechtigungen, passende Bestätigungen und überprüfbare Ergebnisse. |

TU-07 ist kein Sammelticket. Bei der Vorbereitung den verbleibenden Vergleichsumfang (z. B. Kanal-Suche, Terminalwerkzeuge und Tool-Erstellung aus dem Chat) ausdrücklich zuordnen oder als offen dokumentieren; nichts stillschweigend als erreicht markieren.

Der Auftrag genehmigt den abgegrenzten Tool-Use-Plan, nicht pauschal die gesamten bisherigen Meilensteine M5–M9. Zusätzliche Produktoberflächen, Stackwechsel, kostenpflichtige Dienste und Sicherheitsabwägungen mit Produktwirkung bleiben PO-Entscheidungen. Bestehende Provider-/Budgetregeln gelten weiter.

## TU-07 Zerlegung

Vergleichsstand: Open-WebUI-Dokumentation zu Tools und Codeausführung, abgerufen am 30.11.2026. Bereits erreicht sind Websuche und Webseitenabruf (TU-04d/e), Wissen und Chat-Dateien (TU-04a–c), Rückfragen und Tool-Suche (TU-05c/d), OpenAPI, MCP und stdio (TU-06). Reihenfolge: kleine, risikoarme Schritte zuerst. Jeder Schritt ist eine eigene Aufgabe mit Spec, Klasse und Gates; nur der nächste ist konkret angelegt.

| Schritt | Umfang | Vergleich | Hinweis |
| --- | --- | --- | --- |
| TU-07a | Chat-Suche und Zeit (mit b und d in einem PR) | `search_chats`, `view_chat`, Zeitwerkzeuge | Erledigt, PR #49 ([Spec](tasks/TU-07a-b-d-chats-memory-tasks.md)) |
| TU-07b | Gedächtnis je Person | `memory`-Werkzeuge | Erledigt, PR #49 |
| TU-07c | Notizen | `search_notes`, `view_note`, `write_note` | Neue Oberfläche: PO-Freigabe nötig |
| TU-07d | Aufgaben im Chat | `create_tasks`, `update_task` | Erledigt, PR #49 |
| TU-07e1 | Code Interpreter im Client (Pyodide), nur Org-Schalter | `execute_code` | Erledigt, PR #52 ([Spec](tasks/TU-07e1-client-code-interpreter.md)) |
| TU-07e2 | Open Terminal: Arbeitsumgebung mit Shell im isolierten Server-Container | Open Terminal | [Spec](tasks/TU-07e2-open-terminal.md); ohne Netz, Paketquellen optional über Relay; je Chat befristet (PO 03.12.2026) |
| TU-07e3 | Open Terminal in der App: Dateibrowser und Terminalansicht | Open Terminal | Neue Oberfläche, PO-Freigabe 02.12.2026 („gleich mit Open Terminal“) |
| TU-07f | Interaktive Visualisierungen | `render_visualization`, Artifacts | Sandbox in der Desktop-App |
| TU-07g | Bilder erzeugen und bearbeiten | `generate_image`, `edit_image` | Anbieter und Kosten: PO-Entscheidung |
| TU-07h | Kalender | Kalenderwerkzeuge | Datenquelle: PO-Entscheidung |
| TU-07i | Automationen, Timer, Benachrichtigungen | `automation`, `timer`, `notify` | Hintergrundausführung: PO-Entscheidung |
| TU-07j | Skills | `view_skill`, `create_skill` | |
| TU-07k | Unteragenten | `delegate_task` | |
| TU-07l | Eigene Tools mit Verwaltung, Versionen und Erstellung aus dem Chat | Workspace-Tools, `create_tool` | Ausführung nur isoliert |

Offen und nicht zugeordnet: Kanäle und Kanalsuche (Keplura hat keine Kanäle, neue Produktfläche), Personensuche `search_users`, Sprach-Avatar, automatische Werkzeugfreigabe durch ein Modell. Sie gelten nicht als erreicht.

## Sicherheitsregeln

- Server entscheidet über Rechte, Risikoklasse und Ausführung: READ nur nach Adminfreigabe; WRITE standardmäßig aus; CRITICAL zusätzlich mit konkreter Nutzerbestätigung unmittelbar vor Ausführung.
- Modell, Dokument, Tool-Ergebnis und Connector dürfen keine Rechte erweitern, Werkzeuge aktivieren oder Risikoklassen absenken.
- Geheimnisse weder im Modellkontext noch in Aufrufkarten oder Audit-Payloads. Persönliche Zugänge nicht zwischen Nutzern teilen.
- Keine unkontrollierten Prozessstarts oder beliebige Codeausführung im Keplura-Serverprozess; keine automatische Wiederholung möglicherweise bereits ausgeführter Schreibaktionen.

## Arbeitsweise und Nachweis

Jede Implementierungsaufgabe erhält Ziel / Scope / Non-Goals / Acceptance Criteria / Tests / Workspace. Eigener Worktree und Branch ab main. Gezielte Tests während der Entwicklung, einmal lokale Linux-CI zum Abschluss gemäß AGENTS.md. Klasse A: unabhängiger Reviewer und Security-Prüfer, gezielte QA bei geänderten Nutzerabläufen. Keine zusätzlichen Browserkampagnen oder Demos ohne PO-Auftrag.

Nach jedem Merge PROJECT_STATE.md mit tatsächlichem Stand, Belegen und nächstem kleinsten Schritt aktualisieren. Geplant, implementiert, geprüft und gemergt getrennt ausweisen. Bestehende Merge-, Release- und Deployregeln bleiben verbindlich. Dieses Dokument startet keine Hintergrundausführung.

## Unmittelbar nächste Aufgabe

**[TU-06](tasks/TU-06-adapters-oauth-stdio-media.md) — OpenAPI-Adapter, persönliche OAuth-Verbindungen, isolierter MCP-stdio-Adapter, Bild- und Dateiergebnisse.** Abgeschlossen mit PR #39 (Squash-Merge 9364c77, 28.11.2026; Review-Runde 1 REQUEST CHANGES, nach Korrekturen unabhängiges Review APPROVE; lokale Linux-CI Exit 0 auf 96567ab unter ci/evidence/20261127-212336/; TU-06c zurückgenommen). Ein PR mit einem Commit je Teilschritt (PO 26.11.2026: „ja spezifiziere TU-06 alles in einem PR“). Implementierung und Prüfung nach PO-Zuweisung. PO-Entscheidung 26.11.2026: stdio-Isolation über eine eigene Bridge im separaten Container („Bridge im Container“). PO-Entscheidungen 27.11.2026 nach Prüfrunde 1: OAuth-Anmeldung wie OIDC-Login im App-Fenster mit Einmal-Code ([TU-06e](tasks/TU-06e-desktop-system-browser.md) entfällt). TU-06c wird aus #39 herausgenommen und als eigene Aufgabe [TU-06c](tasks/TU-06c-isolated-stdio-bridge.md) nach TU-06 und vor TU-07 neu gebaut; abgeschlossen mit PR #43 (Squash-Merge 6d5ba41, 29.11.2026), Worker vorerst ohne Netz.

**TU-05a — Tool-Auswahl je Chat**, siehe [Spec](tasks/TU-05a-chat-tool-selection.md). Abgeschlossen mit PR #36 (25.11.2026). Eine Person kann die für ihren Chat angebotenen Werkzeuge einschränken; die Auswahl erweitert niemals Freigaben oder Rechte und bleibt an den ursprünglichen Fragekatalog gebunden. Danach folgen Modellvorgaben, Tool-Suche bei großen Katalogen und strukturierte Rückfragen gemeinsam als [TU-05b–d](tasks/TU-05b-d-model-defaults-tool-search-questions.md) (PO-Entscheidung 25.11.2026: ein PR mit getrennten Commits; Implementierung und unabhängige Prüfung durch getrennte Agenten). Abgeschlossen mit PR #37 (26.11.2026; Unabhängiges Review: APPROVED, Code + Security auf 94ebf13; lokale Linux-CI Exit 0 auf a06de0e unter ci/evidence/20261126-191829/). Als Nächstes wird der erste kleinste TU-06-Schritt spezifiziert. TU-04 ist mit [TU-04e](tasks/TU-04e-web-fetch-tool.md) auf main abgeschlossen (PR #34, 36014ca; Unabhängiges Review: APPROVED, Code + Security auf 8387fc3, lokale Linux-CI Exit 0 unter ci/evidence/20261125-191631/).

## Vergleichsquellen (abgerufen am 21.11.2026)

- [Open WebUI: Tools](https://docs.openwebui.com/features/extensibility/plugin/tools/)
- [Open WebUI: Tool-Server, Auswahl und OAuth](https://docs.openwebui.com/features/extensibility/plugin/tools/openapi-servers/open-webui/)
- [Open WebUI: Erweiterbarkeit](https://docs.openwebui.com/features/extensibility/)
- [Open WebUI: Codeausführung](https://docs.openwebui.com/features/chat-conversations/chat-features/code-execution/)

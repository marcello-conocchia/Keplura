# TU-07a, b, d — Chat-Suche und Zeit, Gedächtnis, Aufgaben

Status: **In Umsetzung.** Erste Schritte aus TU-07 ([Zerlegung](../TOOL_USE_PLAN.md#tu-07-zerlegung)). PO 30.11.2026 („Ja mach A“): a, b und d in **einem PR mit einem Commit je Schritt**, eine gemeinsame Spec, ein CI-Lauf am Ende, eine Prüfrunde (Ausnahmeregel vom 25.11.2026). Implementierung und unabhängige Prüfung (Code + Security) getrennt.

Klasse A: Lesezugriff auf Chatverläufe und dauerhaft gespeicherte persönliche Angaben, also Daten mit Personen- und Mandantenbezug.

## Gemeinsame Regeln

- Alle Werkzeuge sind eingebaute Adapter mit fester Risikoklasse. Modell, Dokument oder Werkzeugergebnis können sie nicht ändern.
- **Org-Schalter, standardmäßig aus.** `chat_tools_enabled` gilt für Chat-Suche, Zeit und Aufgaben, `memory_enabled` für das Gedächtnis. Nur Org-Owner schalten sie, jede Änderung wird protokolliert und erhöht eine eigene Revision. Ausstehende Karten der betroffenen Werkzeuge werden beim Abschalten abgebrochen.
- Zugriffe binden immer Person, Organisation und bestehende Mitgliedschaft in derselben Abfrage. Fremde und unbekannte IDs liefern dieselbe feste Meldung.
- Inhalte aus Chats und Gedächtnis gelten als interne Inhalte (`internal`). Folgeargumente daraus werden wie in TU-04c privat markiert. Für Chats und Gedächtnis speichert die Karte nur Fundstellen, der Text wird bei jeder Anzeige mit derselben Bindung neu gelesen.

## TU-07a — Chat-Suche und Zeit

Vergleich: Open WebUI `search_chats`, `view_chat`, `get_current_timestamp`, `calculate_timestamp`.

- `chat_search(query≤200)` READ: wörtliche Suche ohne Groß-/Kleinschreibung in Titeln und Nachrichten der eigenen Chats dieser Organisation, höchstens 8 Treffer. Der aktuelle Chat ist ausgeschlossen. Ergebnis: Chat-ID, Titel, Datum, kurze Fundstelle.
- `chat_read(chatId, offset, length≤4000)` READ: Ausschnitt des Verlaufs (Rolle und Text je Nachricht).
- `time_now(timezone?)` und `time_calculate(base, amount, unit, timezone?)` READ ohne Datenzugriff: ISO-8601, IANA-Zeitzonen, Beträge begrenzt.

## TU-07b — Gedächtnis je Person

Vergleich: Open WebUI `search_memories`, `list_memories`, `add_memory`, `replace_memory_content`, `delete_memory`.

- Einträge je Person und Organisation, höchstens 100, je Eintrag höchstens 500 Zeichen.
- `memory_list` und `memory_search(query)` READ.
- `memory_add(content)`, `memory_update(memoryId, content)` und `memory_delete(memoryId)` sind **CRITICAL**: Jede Änderung braucht die konkrete Bestätigung der Person auf der Karte. Grund: Eine Prompt-Injection aus Dokumenten, Webseiten oder Werkzeugergebnissen darf sich nicht unbemerkt dauerhaft in künftige Chats schreiben.
- Die Person kann ihre Einträge über die API lesen und löschen (`GET`/`DELETE /api/v1/orgs/{orgId}/memories`). Eine eigene Oberfläche in der App ist nicht Teil dieser Aufgabe.
- Beim Austritt aus der Organisation werden die Einträge gelöscht.

## TU-07d — Aufgaben im Chat

Vergleich: Open WebUI `create_tasks`, `update_task`.

- Eine Aufgabenliste je Chat, höchstens 20 Einträge, Titel höchstens 200 Zeichen, Status `open`, `in_progress` oder `done`.
- `task_list` READ, `task_create(titles[])` und `task_update(taskId, status)` WRITE. Sie ändern nur die Liste des aktuellen eigenen Chats und laufen nach Adminfreigabe ohne Einzelbestätigung.
- Anzeige über die Werkzeugkarten. Eine eigene Listenansicht im Chat ist nicht Teil dieser Aufgabe.

## Bedrohungen und Pflichttests

| # | Angriff | Abwehr | Pflichttest |
|---|---|---|---|
| C1 | Fremde Chat-, Gedächtnis- oder Aufgaben-ID raten oder aus einem Ergebnis übernehmen | Bindung an Person, Org, Mitgliedschaft (Aufgaben zusätzlich an den aktuellen Chat). Gleiche feste Meldung | Integration: fremde Person, fremde Org, beendete Mitgliedschaft, gelöschter Chat, alle ohne Inhalt und ohne Änderung |
| C2 | Suche über die Organisation hinweg | Org-Filter in derselben Abfrage | Integration: gleicher Begriff in zwei Orgs, nur eigene Treffer |
| C3 | Prompt-Injection in einem alten Chat oder Eintrag erweitert Rechte oder aktiviert Werkzeuge | Ergebnis bleibt Werkzeugtext ohne Wirkung auf Freigaben | Integration: Inhalt mit Anweisung, keine neue Freigabe, kein CRITICAL-Aufruf ohne Bestätigung |
| C4 | Inhalte fließen über Folgeargumente in schreibende Werkzeuge | Private Markierung wie TU-04c | Integration: Wert aus `chat_read` in einem schreibenden Argument wird markiert |
| C5 | Dauerhafte Injection über das Gedächtnis | Jede Änderung CRITICAL mit Karte und Bestätigung | Integration: `memory_add` ohne Bestätigung speichert nichts, mit Bestätigung genau den gezeigten Text |
| C6 | Übergroße Ergebnisse, teure Suche, zu viele Einträge | Grenzen für Treffer, Zeichen, Suchbegriff, Einträge und Aufgaben | Unit und Integration |
| C7 | Ungültige Zeitzone oder Rechenwerte | Feste Fehlermeldung | Unit |
| C8 | Schalter aus oder keine Freigabe | Werkzeuge erscheinen nicht und laufen nicht, ausstehende Karten werden abgebrochen | Integration |
| C9 | Daten bleiben nach Austritt aus der Org | Gedächtnis wird mit der Mitgliedschaft gelöscht | Integration |

## Hinweise aus der Umsetzung

- Mit beiden Schaltern hat der Katalog mehr als 12 Werkzeuge. Dann gilt wie seit TU-05c die Werkzeugsuche: Das Modell schaltet Werkzeuge zuerst mit `tool_search` frei.
- Die PostgreSQL-Probe `BuiltinToolsPostgresProbeTest` lief am 30.11.2026 grün gegen PostgreSQL 16 (pgvector/pgvector:pg16), zusammen mit der bestehenden `AttachmentPostgresProbeTest`.
- Prüfrunde 1: Die Obergrenzen für Gedächtnis und Aufgaben sperren zuerst die Mitgliedschaft bzw. den Chat und zählen dann in derselben Transaktion. Die Probe prüft das seit 02.12.2026 mit parallelen Aufrufen gegen PostgreSQL 16 (grün).

## Non-Goals

- keine semantische Suche, keine Indizes ohne nachgewiesenen Bedarf;
- keine Chats oder Einträge anderer Personen, auch nicht für Admins;
- keine neue Oberfläche außer den zwei Schaltern in den Werkzeugeinstellungen der Organisation;
- keine Notizen (TU-07c, eigene PO-Entscheidung).

## Acceptance Criteria

1. C1–C9 haben grüne Tests, die ohne die Abwehr rot wären.
2. Die Migration ist additiv. PostgreSQL-Probe für die neuen Abfragen.
3. Einmal lokale Linux-CI am Ende als Nicht-root mit acl. Unabhängiges Code- und Security-Review gemäß AGENTS.md.

## Workspace

Eigener Worktree auf Branch `feat/tool-use-tu07abd` ab main. Ein Commit je Teilschritt. Merge nur nach PO-Freigabe.

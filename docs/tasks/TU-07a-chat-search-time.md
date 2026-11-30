# TU-07a — Chat-Suche und Zeit als eingebaute Werkzeuge

Status: **Spezifiziert, nicht gestartet.** Erster Schritt aus TU-07 ([Zerlegung](../TOOL_USE_PLAN.md#tu-07-zerlegung)). Rollen wie bei TU-06f: Implementierung und unabhängige Prüfung getrennt.

Klasse A: Lesezugriff auf Chatverläufe, also auf Daten mit Personen- und Mandantenbezug.

## Ziel

Das Modell kann frühere Chats der fragenden Person finden und lesen („Was hatten wir letzte Woche zum Angebot Müller?“) und die aktuelle Zeit abfragen sowie Zeitpunkte berechnen. Vergleich: Open WebUI `search_chats`, `view_chat`, `get_current_timestamp`, `calculate_timestamp`.

## Scope

- Eingebauter Adapter `chats` mit den READ-Werkzeugen
  - `chat_search(query, limit≤8)`: wörtliche Suche ohne Groß-/Kleinschreibung in Titeln und Nachrichten. Ergebnis: Chat-ID, Titel, Datum, kurze Fundstelle.
  - `chat_read(chat_id, offset, max_chars≤4000)`: Ausschnitt eines Chats.
- Eingebauter Adapter `time` mit `time_now(timezone?)` und `time_calculate(base, offset)`. Beide ohne Datenzugriff, ISO-8601, IANA-Zeitzonen, feste Grenzen.
- Nur Chats, die die fragende Person selbst angelegt hat, in der aktuellen Organisation und mit bestehender Mitgliedschaft. Den aktuellen Chat schließt die Suche aus.
- Org-Schalter wie bei den Wissenswerkzeugen (TU-04), standardmäßig aus. Adminfreigabe READ wie bei allen Werkzeugen.
- Ergebnisse aus fremden Chats gelten als interne Inhalte. Folgeargumente daraus werden wie in TU-04c als privat markiert.

## Bedrohungen und Pflichttests

| # | Angriff | Abwehr | Pflichttest |
|---|---|---|---|
| C1 | Fremde Chat-ID raten oder aus einem Ergebnis übernehmen | Abfrage immer mit Person, Organisation und Mitgliedschaft. Unbekannte und fremde IDs liefern dieselbe feste Meldung | Integration: fremde Person, fremde Org, beendete Mitgliedschaft, gelöschter Chat, alle ohne Inhalt |
| C2 | Suche über die Organisation hinweg | Org-Filter in derselben Abfrage | Integration: gleicher Suchbegriff in zwei Orgs, nur eigene Treffer |
| C3 | Prompt-Injection in einem alten Chat erweitert Rechte oder aktiviert Werkzeuge | Ergebnis ist Werkzeugtext ohne Wirkung auf Freigaben (TU-01/TU-03) | Integration: Chatinhalt mit Anweisung, keine neue Freigabe, kein zusätzlicher Aufruf ohne Bestätigung |
| C4 | Inhalte fließen über Folgeargumente in schreibende Werkzeuge | Private Markierung wie TU-04c | Integration: Wert aus `chat_read` in WRITE-Argument wird markiert und nicht auf der Karte angezeigt |
| C5 | Übergroße Ergebnisse, teure Suche | Grenzen für Treffer, Zeichen und Suchbegriff (≤200 Zeichen), Abfrage mit Zeitlimit | Unit und Integration |
| C6 | Ungültige Zeitzone oder Rechenwerte | Feste Fehlermeldung, keine Ausnahme im Modelltext | Unit |
| C7 | Schalter aus oder keine Freigabe | Werkzeuge erscheinen nicht und laufen nicht | Integration |

## Non-Goals

- keine semantische Suche über Chats, keine Indizes außer bei nachgewiesenem Bedarf;
- keine Chats anderer Personen, auch nicht für Admins;
- keine Änderung oder Löschung von Chats durch Werkzeuge.

## Acceptance Criteria

1. C1–C7 haben grüne Tests, die ohne die Abwehr rot wären.
2. PostgreSQL-Probe für die Suchabfrage, wenn sie andere SQL-Funktionen nutzt als H2.
3. Einmal lokale Linux-CI am Ende als Nicht-root mit acl. Unabhängiges Code- und Security-Review gemäß AGENTS.md.

## Workspace

Eigener Worktree auf Branch `feat/tool-use-tu07a` ab main. Draft-PR, Merge nur nach PO-Freigabe.

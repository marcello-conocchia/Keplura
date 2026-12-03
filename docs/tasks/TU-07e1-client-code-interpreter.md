# TU-07e1 — Code Interpreter im Client (Pyodide)

Status: **Spezifiziert, nicht begonnen.** Erster Schritt von TU-07e ([Zerlegung](../TOOL_USE_PLAN.md#tu-07-zerlegung)). PO 02.12.2026 im Chat: Code läuft **im Client (Pyodide)**; Freigabe **nur über einen Org-Schalter**, ohne Einzelbestätigung; Open Terminal kommt **gleich mit** in TU-07e (als eigene Folgeschritte TU-07e2 und TU-07e3). Implementierung und unabhängige Prüfung (Code + Security) getrennt.

Klasse A: neue Laufzeitabhängigkeit (Pyodide), Ausführung von modellgeschriebenem Code im Client, Ergebnisse eines nicht vertrauenswürdigen Clients fließen in die Werkzeugschleife.

## Ziel

Das Modell kann Python-Code schreiben und ausführen lassen, z. B. für Rechnungen, Tabellenauswertung und Diagramme. Der Code läuft in der Desktop-App bzw. Browser-Oberfläche der Person in einer abgeschotteten Pyodide-Umgebung, nie im Keplura-Server. Ausgaben und Diagramme gehen als Werkzeugergebnis zurück in dieselbe Frage.

Vergleich: Open WebUI `execute_code(code)` mit der Pyodide-Engine (dort Standard).

## Scope

- **Werkzeug `execute_code(code≤20 000 Zeichen)`**, eingebauter Adapter, Werkzeugart `code`. Risikoklasse READ ohne Einzelbestätigung (PO 02.12.2026). Grund: Der Code hat kein Netz und kann außerhalb seiner Sandbox nichts ändern. Die Karte zeigt den Code immer an.
- **Org-Schalter `codeInterpreterEnabled`**, standardmäßig aus. Nur Org-Owner schalten ihn, jede Änderung wird protokolliert und erhöht eine eigene Revision. Ausstehende Ausführungen werden beim Abschalten abgebrochen. Schalter in den Werkzeugeinstellungen der Organisation; Werkzeugart `code` auch in Chat-Auswahl und Modellvorgaben.
- **Ablauf in der laufenden Frage:**
  1. Der Server legt eine Karte mit Status „wartet auf Ausführung“ und einer einmaligen, zufälligen Ausführungs-ID (≥ 128 Bit) an und schickt den Auftrag über den bestehenden Antwort-Stream an genau diese Sitzung.
  2. Der Client führt den Code aus und meldet das Ergebnis per `POST` (Sitzung + CSRF) an den Server.
  3. Der wartende Aufruf im Server nimmt das Ergebnis an und die Werkzeugschleife läuft in derselben Frage weiter. Mehrere Ausführungen je Frage sind möglich, im Rahmen der bestehenden Limits (acht Aufrufe, gemeinsames Zeitbudget).
  4. Antwortet der Client nicht innerhalb von 30 s (Stream getrennt, App geschlossen, Endlosschleife), endet der Aufruf mit fester Meldung „Ausführung nicht abgeschlossen“. Spätere Ergebnisse werden abgewiesen.
- **Sandbox im Client:** Pyodide läuft in einem eigenen Web Worker ohne DOM, ohne Zugriff auf Sitzung, CSRF-Token, Tauri-IPC oder App-Speicher. Der Worker hat **kein Netz**: Eine eigene CSP (`connect-src 'none'`, nur lokale Skripte und `wasm-unsafe-eval`) verhindert `fetch`, `XMLHttpRequest`, `WebSocket`, `importScripts` von fremden Adressen und `pyodide.http`. Nach 30 s wird der Worker beendet und neu gestartet.
- **Zustand:** Ein Worker je geöffnetem Chat, Variablen und Dateien bleiben zwischen Ausführungen erhalten, bis der Chat gewechselt, die App geschlossen oder der Worker nach Zeitüberschreitung neu gestartet wird.
- **Pakete:** Pyodide in fester Version, **lokal mitgeliefert** (kein CDN, keine Nachinstallation, kein `micropip`). Paketauswahl wie Open WebUI ohne Netzpakete: numpy, pandas, matplotlib, scipy, openpyxl, python-docx, python-pptx, sympy, regex, pytz und die Standardbibliothek. Die Entwicklung legt die endgültige Liste mit einem Größenbudget fest (Ziel: höchstens 60 MB zusätzlich im Installer) und dokumentiert sie.
- **Dateien:** Anhänge des aktuellen Chats lädt der Client auf Anforderung des Codes über die bestehende Anhang-API (mit deren Rechteprüfung) nach `/mnt/uploads/`. Andere Daten erreicht der Code nicht.
- **Ergebnis:** stdout/stderr zusammen höchstens 16 000 Zeichen, Rückgabewert, Fehlertext, bis zu 4 Bilder (PNG oder JPEG, je höchstens 2 MB, z. B. matplotlib). Bilder werden serverseitig geprüft und als Werkzeugartefakte wie in TU-06 gespeichert und angezeigt.
- Das Ergebnis gilt als **interner Inhalt** (`internal`), weil der Code Anhänge lesen kann. Folgeargumente daraus werden wie in TU-04c privat markiert.
- Gleiches Verhalten in der Desktop-App und in der Browser-Oberfläche, die der Server ausliefert.

## Bedrohungen und Pflichttests

Jede Zeile braucht mindestens einen Test, der ohne die Abwehr rot wäre. Tests mit „Client“ laufen im echten Worker (Browser-Test bzw. Webview), nicht nur als Unit-Test mit Attrappe.

| # | Angriff | Abwehr | Pflichttest |
|---|---|---|---|
| P1 | Code schickt Daten ins Netz oder ruft die Keplura-API mit der Sitzung der Person auf | Worker ohne Netz per CSP, kein Zugriff auf Sitzung, Cookies und Tauri-IPC | Client: `fetch`, `XMLHttpRequest`, `WebSocket`, `importScripts`, `pyodide.http` und ein Aufruf der Keplura-API scheitern |
| P2 | Code liest App-Daten: CSRF-Token, `localStorage`, DOM, andere Chats | Eigener Worker ohne DOM und ohne geteilten Speicher | Client: Zugriffe scheitern bzw. liefern nichts |
| P3 | Endlosschleife oder Speicherfresser legt die App lahm | Worker-Zeitlimit 30 s, Abbruch und Neustart, Oberfläche bleibt bedienbar | Client: Endlosschleife endet, nächste Ausführung läuft |
| P4 | Gefälschtes Ergebnis: andere Person, anderer Chat, andere Sitzung, Wiederholung, Ergebnis ohne Auftrag | Bindung an Person, Org, Chat, Karte und einmalige Ausführungs-ID; nur ein Ergebnis je Ausführung | Integration: alle Fälle abgewiesen, Karte unverändert |
| P5 | Übergroße oder schädliche Ergebnisse, z. B. SVG mit Skript oder falscher Bildtyp | Grenzen für Text und Bilder, Prüfung nach Inhalt, Anzeige nach den Artefaktregeln aus TU-06 | Unit und Integration |
| P6 | Ausgabe enthält Anweisungen an das Modell | Ergebnis bleibt Werkzeugtext ohne Wirkung auf Freigaben | Integration: keine neue Freigabe, kein CRITICAL-Aufruf ohne Bestätigung |
| P7 | Inhalte aus Anhängen fließen über das Ergebnis in externe Werkzeuge | Ergebnis gilt als intern, private Markierung wie TU-04c | Integration |
| P8 | Schalter aus, Werkzeugart abgewählt oder keine Freigabe | Werkzeug wird nicht angeboten, ausstehende Ausführungen werden abgebrochen, spätere Ergebnisse abgewiesen | Integration |
| P9 | Client antwortet nie | Zeitlimit, feste Meldung, Frage läuft bzw. endet sauber | Integration |
| P10 | Manipulierte Pyodide-Dateien oder Nachladen von fremden Servern | Feste Version mit Prüfsummen im Lockfile, nur lokale Dateien, App-CSP ohne fremde Quellen | Build-Prüfung: Prüfsummen und keine externe URL; Client: Laden fremder Adressen scheitert |
| P11 | Code lädt fremde Anhänge | Nur Anhänge des aktuellen Chats über die bestehende API mit Rechteprüfung | Integration: fremde Anhang-ID ohne Inhalt |

## Non-Goals

- keine Ausführung im Keplura-Server und kein Server-Container (das ist Open Terminal, TU-07e2);
- keine Shell, keine anderen Sprachen als Python, keine Paketinstallation zur Laufzeit;
- kein Netz für den Code, auch nicht über Freigabelisten;
- keine Ausführungs-Schaltfläche an Codeblöcken für die Person (nur das Werkzeug für das Modell);
- keine Speicherung des Worker-Zustands über App-Neustarts.

## Acceptance Criteria

1. P1–P11 haben grüne Tests, die ohne die Abwehr rot wären.
2. Die Migration für den Schalter ist additiv.
3. Pyodide-Version, Paketliste, Prüfsummen und zusätzliche Installer-Größe sind im PR dokumentiert.
4. Einmal lokale Linux-CI am Ende als Nicht-root mit acl. Unabhängiges Code- und Security-Review gemäß AGENTS.md.

## Workspace

Eigener Worktree auf Branch `feat/tool-use-tu07e1` ab main. Draft-PR, Merge nur nach PO-Freigabe.

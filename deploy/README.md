# Deploy -- Keplura ausliefern und betreiben

Dieses Verzeichnis enthaelt die Auslieferungsarte f **Server + Desktop** fuer
einen echten Betrieb (DEPLOY-BUNDLE, t_bc138a04):

| Datei | Zweck |
|---|---|
| `compose.prod.yml` | **Produktions-Stapel**: PostgreSQL 16+pgvector persistent, Server-Image (Build aus diesem Repo), HEALTHCHECKS, Restart-Policies, Volumes, Ports nur loopback |
| `Dockerfile.server` | Server-Image: MVN-Build im Image-Container (Stage 1), JRE-Runtime + Nicht-Root-User (Stage 2) |
| `.env.production.example` | Vorlage mit ALLE noetigen Variablen (Provider-Presets, DB-Creds, Limits) -- nur ASCII-Platzhalter, niemals echte Secrets |
| `docker-compose.yml` | **unveraendert**: Dev-Infrastruktur (nur DB + Provider-Profile) fuer einen lokal gestarteten Server-Prozess -- kein Deployment-Stapel |
| `tools/` | Operator-Werkzeuge (Konto-Seed/Verify, Argon2-Hash) -- laufen gegen das Produkt-JAR, keine Produktaenderung |
| `smoke_api.cjs` | Akzeptanz-Smoke Login->Org->Space->KB->Upload->RAG->Chat->Historie gegen einen laufenden Server (hermetischer Mock-Upstream inklusive) |

Backup und Restore gehoeren zur Auslieferung, liegen aber wie gewohnt unter
`scripts/backup.sh` und `scripts/restore.sh` (nahe Bedienung unten in Schritt 6).

---

## 1. Vollstaendiger Installationspfad

### 1.1 Server (ein Mittelstands-Host, Linux x86_64, 4+ GB RAM)

Voraussetzungen: Docker **oder** Podman mit Compose-Erweiterung, git, openssl.
Empfohlen: 16 GB RAM (CPU-Betrieb mit `qwen2.5:7b`), ca. 15 GB Platz fuer Modelle.

**Ein-Befehl-Installation (SERVER-PAKET, ADR-0010):**

```bash
git clone <repo-url> /opt/keplura && cd /opt/keplura/deploy
./install.sh --admin-email admin@firma.example      # mit GPU: zusaetzlich --gpu
```

Das Skript legt beim ersten Lauf `.env.production` (Modus 600) mit zufaelligem
DB-Passwort, Secrets-Master-Key und Erst-Admin-Passwort an (Zugangsdaten stehen
nur in `.env.production`, das Passwort wird nicht im Terminal ausgegeben), baut den Server, startet PostgreSQL+pgvector, Ollama,
zieht Chat- (`qwen2.5:7b`) und Embedding-Modell (`bge-m3`, mehrsprachig, 1024 dim)
und wartet auf `/api/v1/health`. Erneuter Aufruf ist sicher (vorhandene
`.env.production` bleibt). Die pgvector-Spalte passt sich der Embedding-Dimension
an, solange noch kein Dokument indexiert ist; spaeterer Modellwechsel braucht Re-Index.

Wenn Port 8080 bereits belegt ist: `./install.sh --port 18080`. Der Parameter
gilt für diesen Aufruf; für den dauerhaft gleichen Port
`KEPLURA_SERVER_HOST_PORT=18080` in `.env.production` setzen. Ohne Parameter
verwendet das Skript die Umgebung, anschließend die Datei und sonst 8080.
Eine vorhandene Konfiguration und ihre Zugangsdaten werden nie überschrieben.
Docker bzw. Podman muss vor dem Aufruf laufen.

**Pilotprüfung mit echten Modellen** (Node.js 22+, nach der Installation):

```bash
cd /opt/keplura
node deploy/pilot-check.cjs --base http://localhost:8080 \
  --env-file deploy/.env.production --out /tmp/keplura-pilot-check.json
```

Die Prüfung meldet sich mit dem Erst-Admin an und legt eine eigene Organisation
„Pilotprüfung …“ samt Arbeitsbereich, Wissensbasis und Testdokument an. Sie prüft
den anonymen Zugriff, CSRF, asynchrone Indexierung, echte `bge-m3`-/pgvector-Suche,
eine vollständige `qwen2.5`-Antwort mit Quellen sowie das erneute Laden. Es wird
kein Mock gestartet. Die Beispieldaten bleiben für die anschließende Sichtprüfung
im Browser erhalten. Das Protokoll enthält keine Zugangsdaten. Die Modellantwort
kann auf CPU mehrere Minuten dauern. Dieser Prüflauf gehört auf die Pilot- oder
Testinstanz, da er absichtlich Beispieldaten erzeugt.

Mit `bash deploy/test-install.sh` lässt sich die Argumentprüfung, Konfiguration,
Portwahl und Geheimhaltung der Installer-Ausgabe ohne Container reproduzieren.

Manuell (gleiches Ergebnis):

```bash
cp .env.production.example .env.production && chmod 600 .env.production
#    -> POSTGRES_PASSWORD: openssl rand -hex 24; Master-Key + Bootstrap-Admin setzen
docker compose -f compose.prod.yml --env-file .env.production up -d --build
curl -fsS http://127.0.0.1:8080/api/v1/health   # {"status":"UP"}
```

**Erstes Konto anlegen** (der Prod-Profil-Server hat bewusst keinen
Dev-Seeder -- kein Seed-Overlay in einer Live-Umgebung):

Variante A -- Compose-Stapel (Werkzeuge laufen auf dem Host, INSERT im
DB-Container; braucht ein JDK 21+ auf dem Host, z. B. den Build-Rechner):

```bash
cd /opt/keplura
jar xf server/target/keplura-server-0.1.0.jar BOOT-INF/lib   # libs aus dem Fat-JAR
javac -cp 'BOOT-INF/lib/*' -d /tmp/ic-tools deploy/tools/*.java
read -rs PW                                                    # Passwort nie als Argument
HASH=$(printf '%s' "$PW" | java -cp "/tmp/ic-tools:BOOT-INF/lib/*" deploy.tools.PasswordHashTool 2>/dev/null)
cd deploy
docker compose -f compose.prod.yml --env-file .env.production exec -T db \
  psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" \
  -c "INSERT INTO app_user (email, password_hash, display_name, created_at)
      VALUES ('admin@firma.example','$HASH','Admin',now()) ON CONFLICT (email) DO NOTHING;"
```

Variante B -- Bare-Metal/Server-Netz: dasselbe Werkzeug mit `seed`-Kommando
(setzt den Hash selbst, idempotent -- ein bestehendes Konto wird NIEMALS
ueberschrieben, keine Credential-Reset-Hintertuer):

```bash
cd /opt/keplura/deploy
set -a; . ./.env.production; set +a      # POSTGRES_PASSWORD dient als DB-Zugang
read -rs PW
printf '%s' "$PW" | java -cp "/tmp/ic-tools:../BOOT-INF/lib/*" deploy.tools.AccountTool \
  --url "jdbc:postgresql://127.0.0.1:5432/$POSTGRES_DB" --user "$POSTGRES_USER" \
  --password-env POSTGRES_PASSWORD seed --email admin@firma.example --display-name "Admin"
# dasselbe Werkzeug verified nach jedem Restore:  ... verify --email admin@firma.example
```

Beide Wege nutzen exakt denselben Argon2-Encoder wie der Login-Pfad
(`PasswordHasher` des Servers); das Passwort laeuft ausschliesslich ueber
stdin -- niemals als Prozess-Argument (landet in `ps` und Shell-History).

**TLS-Reverse-Proxy (Produktion Pflicht):** der Server publishet nur auf
`127.0.0.1`, und das Prod-Profil flaggt das Session-Cookie `Secure` -- ohne
TLS-Proxy gibt es keinen Login (die Desktop-App landet zurueck beim
Login-Formular). Sessions sind bewusst In-Memory im Serverprozess gehalten
(kein Session-Store, kein Session-Secret in der ENV): jeder Server-Neustart
bedeutet Re-Login fuer alle Nutzer -- kein Datenverlust, nur ein erneuter
Anmelde-Klick. Minimalbeispiel Caddy auf demselben Host:

```
intranet.firma.example {
    reverse_proxy 127.0.0.1:8080
}
```

### 1.2 Desktop-App installieren

Die Desktop-App ist ein natives Installationspaket; sie spricht HTTPS gegen
den Reverse-Proxy-Host von 1.1.

- **Linux**: `Keplura_0.1.0_amd64.deb` bauen und verteilen
  (`cd desktop && npm ci && npm run tauri build`), installieren:
  `sudo dpkg -i Keplura_0.1.0_amd64.deb`
- **Windows/macOS**: dieselben Befehle auf der jeweiligen Plattform
  (`npm run tauri build` erzeugt .msi/.exe bzw. .app/.dmg). Windows-
  Code Signing und macOS-Notarisation sind PO-Punkte (Kosten/Account);
  Details in `docs/RELEASE_CHECKLIST.md`.

Die Server-URL wird zur BUILD-Zeit eingesetzt (Vite-Env `VITE_SERVER_URL`,
Standard `http://localhost:8080`). Fuer eine Kundeninstallation vor dem
Bauen setzen, z. B.:

```bash
cd desktop
VITE_SERVER_URL=https://intranet.firma.example npm run tauri build
```

### 1.3 Login -> Organisation -> erstes Knowledge-Base

1. App starten -> Login-Maske -> die in 1.1 erzeugten Zugangsdaten.
2. Organisation anlegen (Sidebar-Dialog), z. B. "Firma Nord".
3. Space anlegen (z. B. "Produktion"), darin ein Knowledge-Base
   (z. B. "Betriebsanleitungen").
4. Dokumente hochladen (txt/md/csv/pdf/docx; pdf/docx via Tika-Parser).
5. Chat: Unterhaltung in der Knowledge-Base anlegen -> Fragen werden mit
   Quellenangaben (Citations) beantwortet; Suche liefert pgvector-KNN-Treffer.

## 2. Triage: was loggt wo?

| Was | Wo | Wie |
|---|---|---|
| HTTP-Zugriffe (Pfad, Status, ms -- keine Query-Parameter) | `server`-Container-Log | `docker compose -f compose.prod.yml logs -f server` |
| App-Meldungen (Boot, Flyway, Gateway-Statuswarnungen) | dito (Profil prod = `com.keplura` auf INFO) | dito |
| PostgreSQL (Slow Queries, Verbindungen) | `db`-Container-Log; Standardkonfig des pgvector-Images | `logs -f db` |
| Modell-Provider Ollama | `ollama`-Container-Log | `logs -f ollama` |
| Container-Lifecycle (Restarts, OOM-Kills) | journald des Hosts | `journalctl -u docker` bzw. `-u podman` / `journalctl -t conmon` |
| Desktop-App (Transport-/Renderer-Fehler) | lokal auf dem Client-Geraet (Tauri/webview-Console); kein zentrales Logging | Nutzer:in gefordert -> DevTools im Debug-Build |

Konvention: Logs enthalten keine Passwoerter/Keys und keine Dokumentinhalte;
Request-Logging nennt nur Pfad+Status (M2d-Regel). Fehlermeldungen nennen aus
Sicherheitsgruenden nur Klassennamen, nie Upstream-Details -- fuer tieferes
Debugging kurz `LOGGING_LEVEL_COM_KEPLURA=DEBUG` im Server-Container setzen
und `restart server`.

## 3. Ressourcenbedarf (realistisch)

| Komponente | CPU | RAM | Disk |
|---|---|---|---|
| server (JVM 21, Spring Boot) | 1-2 Kerne | ~0,8-1,5 GB Heap + ~300 MB Overhead | <1 GB Image + Upload-Volumen |
| db (PostgreSQL 16 + pgvector) | 1 Kern | 256 MB shared_buffers Default; pro Verbindung ~10 MB | DB-Daten + WAL; Chunks sind klein (64-dim Vektoren) |
| ollama (optional, CPU) | 2+ Kerne waehrend Generierung | **Modellgroesse + ~0,5 GB**; qwen2.5:0.5b laeuft mit ~1 GB, 7B-Modelle brauchen 8 GB+ | Modellgewichte (~400 MB ... 5 GB+) |

Faustregel: **4 GB RAM / 2 Kerne** reichen fuer einen Testbetrieb mit
Ollama-Modellklasse 0,5-1B; ab ~7B-Modellen 16 GB einplanen oder vLLM-GPU
(preset `vllm`, Hardware ist PO-/Kundenseite). Die Upload-Groesse (Default
20 MiB) begrenzt den Dokument-Pipeline-Speicher; Tika-Parser laufen mit
max. 2 parallelen Extraktionen.

## 4. Was ueberwachen (Monitoring-Mindestsatz)

Kein Monitoring-Stack noetig -- der Stack bringt alles selbst mit:

1. **Liveness**: `/api/v1/health` (200 + `"UP"`). Bereits als Docker-
   HEALTHCHECK im Image UND in `compose.prod.yml` verdrahtet; der
   Restart-Policy-Effekt ist damit automatisch: crun/PATH:container stirbt,
   Healthcheck fails 3x -> Neustart. Externe Pruefung (Statusseite,
   Cron, Icinga -- was auch immer schon da ist):
   `curl -fsS http://127.0.0.1:8080/api/v1/health`
2. **DB-Connectivity**: healthcheck des `db`-Containers
   (`pg_isready`); zusaetzlich zeigt der Server-Boot jede DB-Drift sofort
   (Flyway-Validate failt laut).
3. **Disk auf storage-Volumen**: Uploads wachsen mit dem Dokumentbestand.
   `df -h` auf dem Mount des volumes (`/var/lib/docker/volumes/intracore-prod_storage`) --
   Schwelle ~80 %: Backup/Media-Regel pruefen (Schritt 6). Gleiches gilt
   fuer `pgdata` und (Ollama-)`ollamamodels`.
4. **Logs**: `docker compose ... logs --since 1h server | grep -E 'ERROR|WARN'`
   (cron-faehig) bzw. journald fuer Container-Neustarts.
5. **Modell-Gateway-Status**: `GET /api/v1/system/info` zeigt nur
   `model: configured|mock|none` -- genug fuer die Frage "antwortet der
   Provider ueberhaupt?"; Details nie nach aussen (produktseitige Regel).

## 5. Bare-Metal-Betrieb ohne Container-Runtime

Wo Container nicht konnen (z. B. verschachtelte Rootless-Umgebungen ohne
UID-Mapping, wie unsere CI-Runner -- siehe Evidence-Log des Akzeptanzlaufs),
ist der Komponenten-Pfad dokumentiert und real getestet:

1. PostgreSQL 16 paketiert installieren (+ pgvector), Schema uebernimmt
   Flyway beim Server-Boot (keine Handarbeit).
2. Server: `mvn -B -f server/pom.xml package -DskipTests` ->
   `SPRING_PROFILES_ACTIVE=prod KEPLURA_DB_URL=... java -jar
   server/target/keplura-server-0.1.0.jar` (alle ENVs wie in
   `.env.production.example`).
3. systemd-unit fuer den Java-Prozess ist Operator-Routine; Logs dann ueber
   journald (Triage-Tabelle gilt sinngemass).
4. Desktop/Installer bleiben identisch (1.2).

## 6. Backup & Restore (PFLICHT vor dem ersten Produktivtag einzurichten)

```bash
# taglich (cron), newest 7 behalten:
30 2 * * * /opt/keplura/scripts/backup.sh --out /var/backups/keplura --keep 7 >> /var/log/keplura-backup.log 2>&1
# Test-Restore eines aktuellen Backups in eine Kratz-DB:
scripts/restore.sh /var/backups/keplura/keplura-XXXX --database scratchdb
# Voll-Wiederanlauf (ACHTUNG --force ersetzt die Live-Schema):
scripts/restore.sh /var/backups/keplura/keplura-XXXX --force
```

- backup.sh schreibt pro Lauf EINEN consistenten Ordner:
  `database.dump` (pg_dump -Fc) + `documents.tar.gz` (Upload-Baum) +
  `MANIFEST.txt` (sha256, Version, flags); Rechte 0700/0600 ab dem ersten
  Write (Mandantendaten!). Default stoppt kurz den Server fuer eine
  widerspruchsfreie Kopie; `--online` ist der Kompromiss (erklaert im
  Script-Kopf).
- restore.sh prueft zuerst Integritaet (sha256 + lesbarer Dump/Tar),
  verweigert ohne `--force` das Ueberschreiben einer nicht-leeren DB,
  spielt beide Haelften ein und post-checkt Zeilenanzahlen + Dateien.
- **Medienregel**: Kopien mindestens auf ein zweites Geraet/NAS -- Rotation
  (`--keep`) schuetzt nur vor Platznot, nicht vor einem toten Host.
- Real getestet (Beweis-Log committed):
  `ci/evidence/DEPLOY-BUNDLE-2026-09-08/backup-restore-proof.log` --
  backup -> DROP DATABASE + Uploads loeschen -> restore -> Login,
  pgvector-Suche und Chat-Historie wiederkommen.

## 7. Smoke-Lauf (Akzeptanz selbst wiederholen)

Gegen einen laufenden Prod-Stapel (Provider-ENV zeigt auf den eingebauten
Mock -- nur fuer diesen Lauf!):

```bash
# Server mit Gateway-ENV auf den Mock hochfahren (compose: KEPLURA_GATEWAY_BASE_URL=http://127.0.0.1:19923/v1 temporarily)
node deploy/smoke_api.cjs --base http://127.0.0.1:8080 \
  --email SMOKE-ADRESSE --password 'SMOKE-PASSWORT'
```

Exit 0 und 10 Zeilen `"ok":true` = Org/KB/Upload/RAG/pgvector/Chat komplett
durch. Der Smoke erzeugt eigene Testobjekte (Org "Smoke Org") -- in einer
Live-Umgebung nur auf einer Staging-Instanz fahren.

## 8. Versions- und Update-Politik

SemVer-light: `0.x.y` bis der PO den Beta-Schnitt freigibt
(RELEASE_CHECKLIST). Server und Desktop tragen beide die semantische
Version (pom.xml, tauri.conf.json/package.json); der Smoke prueft
`/api/v1/system/info` gegen die gleiche Ziffer. Aktualisieren:

```bash
cd /opt/keplura && git pull      # Installationsordner; Altinstallationen: /opt/intracore
cd deploy && ./install.sh        # baut, startet, prüft Health; Flyway-Migrationen laufen beim Boot
```

Update immer über `./install.sh` (nicht direkt `docker compose ... up`).
Beim ersten Update nach der Umbenennung IntraCore → Keplura (ADR-0013)
benennt `install.sh` alte `INTRACORE_*`-Einträge in `.env.production` auf `KEPLURA_*` um
(Sicherung: `.env.production.vor-keplura`), Werte und Datenbank bleiben gleich.
Volumes und Compose-Projektname (`intracore-prod`) bleiben bewusst unverändert,
damit Datenbank und Dokumente erhalten bleiben. **Wichtig:** Ein direktes
`docker compose ... up` mit noch nicht umgestellter `.env.production` bricht
den Server-Start bewusst ab (Meldung im Log: alte und neue Umgebungsvariablen
widersprechen sich). Ohne diese Sperre liefe er ohne Master-Key (gespeicherte
Anbieter-Schlüssel unlesbar) und mit Standard-Anbietereinstellungen. Darum zuerst
`./install.sh` oder die Datei von Hand umstellen. Bare-Metal ohne Compose: der Server liest alte
`INTRACORE_*`-Variablen weiter und warnt beim Start (stehen alter und neuer
Name mit verschiedenen Werten nebeneinander, bricht er ab); das JAR heißt jetzt
`keplura-server-<Version>.jar`, Startskripte/systemd-Units entsprechend anpassen
(ein altes `intracore-server-*.jar` in `target/` bleibt sonst liegen und läuft weiter). Neue
Sicherungen heißen `keplura-<Zeit>`; alte `intracore-*`-Sicherungen rotiert
`backup.sh` nicht mehr und können von Hand gelöscht werden. Die Desktop-App hat
eine neue Kennung (`com.keplura.desktop`): alte IntraCore-App deinstallieren,
Keplura installieren, neu anmelden.

```bash
scripts/backup.sh --out /var/backups/keplura   # VOR jedem Update -- Standard!
```

## 9. Pilot: Antwortqualität und lokale Neubewertung

Der Compose-Stack startet zusätzlich die lokale Modell-Laufzeit Hugging Face
Text Embeddings Inference mit `BAAI/bge-reranker-v2-m3` (Apache-2.0,
[Modellkarte](https://huggingface.co/BAAI/bge-reranker-v2-m3)). Der Cache liegt
im persistenten Volume `rerankmodels`. Beim ersten Start werden etwa 2,3 GB
Modellgewichte geladen. Der Dienst hat keinen veröffentlichten Port. Fragen
und Textstellen bleiben im internen Compose-Netz; im Betrieb wird kein
öffentlicher Inferenzdienst aufgerufen. Auf CPU benötigt die Modell-Laufzeit
etwa 3–4 GB zusätzlichen Arbeitsspeicher. Die CPU-Konfiguration lässt die GPU
für Chat und Embeddings frei.

PostgreSQL kombiniert deutsche Volltextsuche und Vektorsuche per Reciprocal
Rank Fusion. Beide Kandidatenlisten sind bereits in SQL auf Mitgliedschaft,
Organisation, Arbeitsbereich und Wissensbasis begrenzt. Bis zu 50 Kandidaten
werden lokal neu bewertet; nur Ergebnisse ab `KEPLURA_RERANKER_MIN_SCORE`
(Standard 0,5) gelangen in den Wissens-Chat. Dieser Modellwert ist ein
Relevanzfilter und keine Garantie, dass jede Aussage einer Antwort korrekt ist.
Ein Ausfall des Rerankers wird als Suchfehler gemeldet. Er wird niemals als
„nichts gefunden“ ausgegeben. Ohne passende Fundstelle liefert der Server
eine feste Nichtfund-Antwort mit leerer Quellenliste, ohne das Chat-Modell
aufzurufen. Freie Chats ohne Wissensbasis verwenden weiter das Sprachmodell.

PDF-Seiten und Abschnittsüberschriften werden beim Indexieren gespeichert.
Bestehende Dokumente erhalten diese Metadaten nach „Erneut verarbeiten“;
alte Chat-Zitate bleiben lesbar. Bei TXT/MD/DOCX werden keine unzuverlässigen
Seitenzahlen erfunden. Die Änderung verwendet die neue Migration V13.

Abnahme gegen die tatsächlich laufende Installation (erzeugt eigene
Beispieldaten, keine Mocks; Node.js 22+):

```bash
node deploy/quality-check.cjs --base http://localhost:8080 \
  --env-file deploy/.env.production --out /tmp/keplura-quality.json
# Optional: mit einem zweitseitigen Test-PDF, dessen Seite 2 die
# Rauchwarnschwelle der Leitwarte von 42 Prozent enthält:
# zusätzlich --pdf /pfad/zum/test.pdf
```

Der Lauf prüft relevante und irrelevante Fragen, Nichtfund bei leerer
Wissensbasis, falsche Organisationspfade und gespeicherte Abschnittsquellen.
`deploy/tools/HybridSearchProbe.java` prüft zusätzlich direkt auf PostgreSQL,
dass ein Volltexttreffer einen absichtlich irreführenden Vektor ausgleichen
kann und alle vier SQL-Berechtigungsgrenzen greifen. Dazu im Build-Container
auf dem Compose-Netz mit dem Runtime-Klassenpfad kompilieren und als normale
Java-Klasse starten (nicht im Java-Source-Launcher, dessen eigener Classloader
den paketinternen Store-Konstruktor nicht verwenden kann). Zugangsdaten kommen
aus der lokalen ENV-Datei; Argumente sind nur Organisations-, Arbeitsbereichs-
und Wissensbasis-ID aus dem Qualitätsprotokoll. Das Werkzeug schreibt keine Daten.

## Isolierte MCP-stdio-Bridge

Das optionale Compose-Profil `mcp-stdio` verbindet Keplura über HTTPS mit
der Bridge. Die Runtime für die Worker läuft getrennt vom Compose-Daemon.

1. Ein dediziertes Linux-Dienstkonto für den Startdienst einrichten. Das
   Konto braucht Rootless-Podman, eigene Sub-UIDs und Sub-GIDs sowie Cgroup-v2-
   Delegation für CPU, Speicher und PID-Limits. Das Konto erhält weder
   Haupt-Daemon-Zugang noch Keplura-Datenbank- oder Provider-Zugangsdaten.
   Den Startdienst als User-Service mit lokaler Podman-Runtime betreiben.
   Für einen dauerhaft aktiven User-Service den Betrieb des User-Managers
   nach Abmeldung am Host entsprechend einrichten.
2. `deploy/mcp-stdio/workers.example.json` als Vorlage für
   `/etc/keplura-stdio/workers.json` verwenden. Probe und Worker als
   geprüfte Images mit vollständigem Digest unter dem Dienstkonto
   vorinstallieren. Die Probe benötigt eine BusyBox-Shell mit `ulimit -f`
   in 512-Byte-Blöcken und liest die effektiven Cgroup-Limits.
   Der Startdienst verweigert bei abweichenden Werten seinen Start. Ein
   Worker-Image enthält das deklarierte Programm und sein Arbeitsverzeichnis
   `/work`. Der Worker ist netzlos und hat keine Host-Mounts.
   In `environment` dürfen keine Geheimnisse stehen. Podman erhält diese
   Werte als Argumente, die in der Prozessliste des Hosts sichtbar sind.
3. Ein gemeinsames Verzeichnis für den Unix-Socket anlegen
   (`/run/keplura-stdio` bzw. `KEPLURA_STDIO_SOCKET_DIR`). Eigentümer
   ist das Startdienstkonto. Die Bridge benötigt über eine eigene gemeinsame
   Gruppe nur Zugriff auf den Socket, keine Schreibrechte im Verzeichnis.
   Beispiel für das Verzeichnis ist Modus `2750`, für den Socket setzt der
   Dienst `0660`. Das Host-Verzeichnis bei jedem Neustart anlegen.
   `KEPLURA_STDIO_SHARED_GID` ist die numerische GID dieser Gruppe.
4. Zwei unabhängige zufällige Schlüssel mit je mindestens 32 druckbaren
   ASCII-Zeichen bereitstellen. Der Startdienst liest `runner.key` aus
   `/etc/keplura-stdio/runner.key` oder aus
   `KEPLURA_STDIO_RUNNER_KEY_FILE`. In das eigene Bridge-Secrets-Verzeichnis
   (`/etc/keplura-stdio/bridge` bzw. `KEPLURA_STDIO_BRIDGE_SECRETS_DIR`)
   gehören eine Kopie von `runner.key`, das getrennte `bridge.key`,
   `bridge.p12` und dessen Passwort in `tls.key`. Die Schlüsseldateien
   sind nur für die jeweiligen Dienstkonten oder deren Gruppen lesbar
   (Modus `0400` oder `0440`). Bridge-Secrets-Verzeichnis und Socket-
   Verzeichnis sind die einzigen Bind-Mounts der Bridge. Beide sind read-only.
5. Startdienst unter dem dedizierten Konto starten. Der Java-Startbefehl ist
   `java -jar keplura-server.jar --mcp-stdio-worker-service`. Die Beispielunit
   `deploy/mcp-stdio/worker.service` dokumentiert den Produktionsstart.
   Danach aus `deploy/` mit der zusätzlichen Compose-Datei starten.

   ```sh
   docker compose --env-file .env.production -f compose.prod.yml -f compose.mcp-stdio.yml --profile mcp-stdio up -d server mcp-stdio-bridge
   ```
 Das Zertifikat im
   PKCS#12-Store muss für `mcp-stdio-bridge` gültig und im Java-Truststore
   von Keplura vertrauenswürdig sein. `KEPLURA_ADMIN_SSRF_ALLOW_CIDRS`
   um den dedizierten Bridge-Subnetzbereich ergänzen, standardmäßig
   `172.31.249.0/24`. Keine Bridge-Ports auf dem Host veröffentlichen.
6. Unter **Administration → MCP-Server** die Adresse
   `https://mcp-stdio-bridge:8090/mcp/<servername>` eintragen, **Isolierte
   stdio-Bridge** auswählen und den Inhalt von `bridge.key` als
   gemeinsamen Zugangsschlüssel hinterlegen. Die Freigabe und Risikoklasse
   jedes Werkzeugs werden wie bei anderen MCP-Servern gesetzt.

Die Bridge und der Startdienst tauschen begrenzte, sitzungsgebundene
stdio-Frames über den Unix-Socket aus. Der Startdienst vermittelt die Daten
über Podman an den Worker. Das Sitzungsende entfernt den Worker. Beim
Neustart entfernt der Startdienst verwaiste Worker seiner Instanz, bevor er
neue Verbindungen annimmt. Die globalen und serverbezogenen Obergrenzen für
offene Worker-Sitzungen stehen in der Runtime-Deklaration. Je Werkzeugaufruf
gilt eine Frist von 12 Sekunden. Bridge und Startdienst bearbeiten jeweils
höchstens drei stdio-Aufrufe gleichzeitig. Diese feste Grenze beschränkt den
Pufferbedarf für gleichzeitig verarbeitete Anfragen und Antworten unabhängig
von der Anzahl offener Sitzungen.

### Netzfreigaben über das Relay

Ohne Angabe bleibt ein Worker netzlos. Braucht ein Werkzeug einen bestimmten
Internetdienst, bekommt sein Server in `workers.json` eine Liste `egress` mit
exakten Hostnamen und Ports, zum Beispiel
`{"host": "api.github.com", "port": 443}`. Wildcards, IP-Adressen und interne
Namen (`localhost`, `.local`, `.internal`, `.arpa`) sind nicht erlaubt,
höchstens 16 Einträge je Server. Die Freigaben stehen nur hier. Die
Admin-Oberfläche zeigt und ändert sie nicht.

- **Weiterleiter:** Sobald ein Server `egress` hat, verlangt die Deklaration
  einen Eintrag `relay` mit Image per Digest und Java-Programm, zum Beispiel
  das Bridge-Image mit `/opt/java/openjdk/bin/java`. Das Image muss
  `/app/keplura-server.jar` enthalten und wird wie die Worker vorinstalliert.
- **Relay-Verzeichnis:** Ein Verzeichnis für die Sitzungs-Sockets anlegen
  (`/run/keplura-stdio-relay` bzw. `KEPLURA_STDIO_RELAY_DIR`). Eigentümer ist
  das Startdienstkonto, Modus genau `0700`. Bei anderen Rechten verweigert der
  Startdienst seinen Start. Das Verzeichnis wird nur in den jeweiligen
  Weiterleiter eingebunden, nie in die Bridge oder einen Worker.
- **Ablauf:** Für einen Server mit Freigaben startet der Startdienst je Sitzung
  einen Pod mit einem Netz-Namensraum, der nur Loopback enthält. Darin laufen
  der Worker und ein Weiterleiter unter getrennten Benutzern und
  PID-Namensräumen. Der Worker erhält `HTTPS_PROXY` und `HTTP_PROXY` auf
  `http://127.0.0.1:3128` sowie `NODE_USE_ENV_PROXY=1`. Diese und weitere
  Proxy- und Zertifikatsvariablen sind in `environment` verboten. Das Relay im
  Startdienst prüft jede `CONNECT`-Anfrage gegen die Freigaben des Servers,
  löst den Namen selbst auf, akzeptiert nur global routbare Adressen und
  verbindet sich mit genau der geprüften Adresse. Nur TLS ist erlaubt. Der Name im
  TLS-ClientHello (SNI) muss dem freigegebenen Host entsprechen.
- **Grenzen je Sitzung:** 8 gleichzeitige Verbindungen, 32 MiB in beide
  Richtungen zusammen, je 5 Sekunden für die Anfrage, die Auflösung, den ClientHello und
  den Verbindungsaufbau, 15 Sekunden Leerlauf. Das Sitzungsende beendet alle
  Verbindungen.
- **Protokoll:** Je Verbindung schreibt der Startdienst eine Zeile mit Server,
  Ziel, Ergebnis, Bytes dieser Verbindung und Bytes der Sitzung. Abgelehnte Namen erscheinen nicht, Inhalte
  und Header nie.

**Restrisiko (PO-Entscheidung 29.11.2026):** Jede Freigabe erlaubt dem
Werkzeug, Daten an diesen Dienst zu senden, zum Beispiel in ein fremdes
Konto bei GitHub. Das Relay bricht TLS nicht auf. Bei Diensten hinter
gemeinsamen CDNs kann ein Werkzeug im TLS-Inneren unter Umständen einen
anderen Host desselben Anbieters ansprechen (Domain Fronting). Nur Dienste
freigeben, denen man diese Möglichkeit zutraut, und Freigaben so eng wie
möglich halten.

Für B10 und B17 `deploy/mcp-stdio/check-bridge-container.py <Container-ID>`
auf die laufende Bridge anwenden. Der Test prüft Mounts und Umgebung per
Runtime-Inspect und gibt keine Umgebungswerte aus.

Die separate Worker-Probe ist auf Linux unter dem rootless Dienstkonto verfügbar.
Dazu `KEPLURA_TEST_STDIO_PROBE_IMAGE` auf den Namen des vorinstallierten
BusyBox-Images mit Digest setzen und im Server-Verzeichnis
`mvn -Dtest=RootlessWorkerProbeTest test` ausführen. Der Test prüft den
Limits-Check und zwei frische Worker-Container. Für die vollständige Abnahme
gelten die Pflichttests in der TU-06c-Spezifikation.

## Open Terminal: Terminal-Dienst (TU-07e2)

Der Terminal-Dienst startet je Chat einen eigenen, gehärteten Container mit Shell. Er läuft
wie der stdio-Dienst als eigener rootless-Podman-Dienst unter einem eigenen Konto. Keplura
erreicht ihn nur über ein privates Unix-Socket mit eigenem Terminal-Schlüssel. Bauweise und
Testplan stehen in [docs/tasks/TU-07e2-design.md](../docs/tasks/TU-07e2-design.md).

**Stand:** Image, Dienst, Container-Abnahme, die Werkzeuge im Chat, der Org-Schalter, die
dauerhaften Löschaufträge, die Anhänge in `uploads` und optionale Paketquellen über das Relay
sind vorhanden. Noch ausstehend ist die Oberfläche der Karten (TU-07e3). Ohne Paketquellen
läuft jede Umgebung ohne Netz.

Einrichtung auf dem Terminal-Host (Ubuntu 24.04, auch WSL2 mit systemd und cgroup v2):

1. Pakete `podman`, `xfsprogs` und `uidmap` installieren und ein Dienstkonto ohne Login
   anlegen, zum Beispiel `keplura-term`, mit subuid/subgid-Bereich.
2. Slots anlegen (einmalig, als root):
   `deploy/terminal/setup-slots.sh keplura-term 16 2147483648 200000`.
   Das Skript legt ein eigenes XFS-Dateisystem mit Projektquoten an, das nur der Pool nutzt.
   Dazu kommen 16 Slots mit je 2 GiB und 200 000 Inodes. Die ausgegebene fstab-Zeile eintragen.
3. Image bauen (als Dienstkonto):
   `podman build --pull=never -f deploy/terminal/Containerfile -t localhost/keplura-terminal:dev deploy/terminal`.
   Danach die Image-ID ermitteln:
   `podman image inspect --format '{{.Id}}' localhost/keplura-terminal:dev`.
   Der Dienst startet nur genau diese ID. Er löst nie einen Tag auf und lädt nie nach.
4. `/etc/keplura-terminal/terminal.json` nach `deploy/terminal/terminal.example.json`
   anlegen und dabei `imageId` eintragen. Einen Schlüssel mit mindestens 32 Zeichen erzeugen
   und unter `/etc/keplura-terminal/terminal.key` ablegen, Rechte `0640`, lesbar nur für
   Dienstkonto und Keplura.
   Die Verzeichnisse unter `/run` liegen in tmpfs und fehlen nach einem Neustart. Deshalb per
   `/etc/tmpfiles.d/keplura-terminal.conf` anlegen (Gruppe `keplura` = Konto des Keplura-Servers):
   ```
   d /run/keplura-terminal       0750 keplura-term keplura      -
   d /run/keplura-terminal-relay 0700 keplura-term keplura-term -
   ```
5. Dienst starten: `java -jar keplura-server.jar --terminal-service`, Beispielunit
   `deploy/terminal/terminal.service`. Der Dienst prüft beim Start rootless, cgroup v2, die
   Image-ID (mit Paketquellen auch das Weiterleiter-Image), jede Slot-Quote und die Deckung des
   Pools. Fehlt eines davon, startet er nicht.

**Container-Abnahme** (T1–T4, T7–T9, T11, T16, Positivläufe): als Dienstkonto. Die Slots
müssen leer sein, und kein Terminal-Dienst darf auf ihnen laufen.

```bash
KEPLURA_TEST_TERMINAL_IMAGE_ID=<Image-ID> KEPLURA_TEST_TERMINAL_SLOTS_DIR=/var/lib/keplura-terminal/slots \
  mvn -f server/pom.xml -Dtest=TerminalContainerAcceptanceTest test
```

Standardgrenzen je Umgebung: 1 CPU, 2 GiB RAM ohne Swap, 64 Prozesse, 256 MiB `/tmp`,
64 MiB für Befehlsausgaben, kein Netz (`network=none`, nur Unix-Sockets). Weitere Grenzen:
- 1 aktive Umgebung je Person, 2 je Org, 8 insgesamt.
- 2 Volumes je Person, 4 je Org. Gestoppte Volumes zählen mit.
- Leerlauf-Stopp nach 15 Minuten, höchstens 60.
- Volume-Frist 7 Tage, höchstens 30. Die Frist läuft auf dem Server
  (`keplura.terminal.retention-days`, Standard 7): Er setzt unbenutzte Umgebungen auf
  `DELETING` und erzeugt einen dauerhaften Löschauftrag, eine Umgebungs-ID wird nie wieder
  vergeben. `retentionDays` des Diensts (Standard 30) ist nur die Absicherung und muss
  mindestens so groß sein wie der Serverwert.
- Uploads und Exporte teilen im Dienst ein festes Übertragungsbudget von 64 MiB. Ist es
  belegt, lehnt der Dienst weitere Übertragungen mit „busy“ ab, statt Speicher nachzufordern.
- Nach dem Ausschalten für eine Org startet keine Nachricht mehr einen Container, die vor dem
  Ausschalten ausgestellt wurde. Ein Start, der beim Ausschalten gerade läuft, wird danach
  sofort wieder gestoppt. Der Server prüft den Schalter vor jeder Nachricht an eine Umgebung erneut.

**Paketquellen (optional, T5).** Standard ist kein Netz. Für `pip install --user` o. Ä. trägt das
Deployment in `terminal.json` exakte Paketquellen und den Weiterleiter ein, mit denselben Regeln
wie bei den stdio-Workern (Abschnitt „Netzfreigaben über das Relay“):

```json
"egress": [{"host": "pypi.org", "port": 443}, {"host": "files.pythonhosted.org", "port": 443}],
"relay": {"image": "<Bridge-Image>@sha256:<Digest>", "program": "/opt/java/openjdk/bin/java"}
```

- Ohne `relay` oder mit `relay` ohne `egress` startet der Dienst nicht. Wildcards, IP-Adressen
  und interne Namen sind nicht erlaubt, höchstens 16 Einträge. Die Admin-Oberfläche zeigt und
  ändert die Freigaben nicht.
- Relay-Verzeichnis `/run/keplura-terminal-relay` (`KEPLURA_TERMINAL_RELAY_DIR`) anlegen:
  Eigentümer ist das Dienstkonto, Modus genau `0700`. Es wird nur in den Weiterleiter
  eingebunden, nie in die Umgebung.
- Jede Umgebung läuft dann als Pod, dessen Netz-Namensraum nur Loopback enthält. Darin laufen
  die Umgebung und der Weiterleiter unter getrennten Benutzern. Die Umgebung erhält
  `HTTPS_PROXY` und `HTTP_PROXY` auf `http://127.0.0.1:3128`. Das Relay im Dienst prüft Host,
  Port, öffentliche Adresse und SNI, nur TLS ist erlaubt. Direkte Verbindungen und DNS aus der
  Umgebung gibt es nicht.
- Die Grenzen des Relays gelten je Containerstart (bis zum Leerlauf-Stopp): 8 gleichzeitige
  Verbindungen und 32 MiB in beide Richtungen zusammen. Große Pakete passen nicht hinein;
  solche Pakete gehören ins Image.
- Abnahme auf dem Host: `TerminalPackageSourceAcceptanceTest` mit zusätzlich
  `KEPLURA_TEST_TERMINAL_RELAY_IMAGE` (und ggf. `KEPLURA_TEST_TERMINAL_RELAY_PROGRAM`).

**Keplura-Server einschalten.** Das Werkzeug erscheint erst, wenn beides gilt:
- Das Deployment setzt `keplura.terminal.enabled=true`, und der Server kann den Schlüssel unter
  `keplura.terminal.key-file` lesen (Standard `/etc/keplura/terminal.key`). Das Socket liegt
  unter `keplura.terminal.socket` (Standard `/run/keplura-terminal/terminal.sock`).
- Der Org-Owner schaltet „Terminal“ unter Modelle → Werkzeuge ein. Der Schalter ist standardmäßig
  aus und wird protokolliert. Beim Ausschalten bricht der Server offene Karten ab und stoppt die
  Umgebungen der Org. Die Volumes bleiben bis zur Frist oder bis „Terminal-Speicher freigeben“.

**Werkzeugrunden mit Terminal.** Die Größe einer mit `write_file` geschriebenen Datei begrenzt
praktisch das Modell, nicht der Server (höchstens 200 000 Zeichen). Werkzeugrunden senden
sonst `max_tokens` aus dem Preset (beim Ollama-Preset höchstens 1 024) und warten 30 s
(`keplura.gateway.timeout-seconds`). Für Runden, die das Terminal anbieten, kann das
Deployment eigene Werte setzen:
- `keplura.terminal.tool-round-max-tokens` (höchstens 65 536, `0` = Preset),
- `keplura.terminal.tool-round-timeout-seconds` (höchstens 300, `0` = Gateway-Wert).

Die Modellzeit aller gepufferten Runden einer Anfrage ist auf 10 Minuten begrenzt. Größere
Dateien erzeugt das Modell besser per `run_command`. Während einer Runde mit Terminal und
während eines laufenden Terminal-Aufrufs sendet der Server alle 15 s einen SSE-Kommentar
(`: keep-alive`). Ein Reverse-Proxy vor Keplura
braucht für `/api/v1/orgs/*/chat/**` ein Lese-Timeout von mindestens 60 s.

**Datenbankgröße je Chat.** Je Frage speichert Keplura höchstens 40 MiB Exportdateien des
Terminals (andere Werkzeuge 10 MiB) und 8 Dateiinhalte aus `write_file` mit je höchstens
200 000 Zeichen (bis etwa 0,8 MB je Inhalt). Bei eingeschaltetem Terminal kommen die
Originaldateien neuer Anhänge hinzu (höchstens 5 je Chat zu je 10 MB). Alles wird mit dem
Chat gelöscht.

**Anhänge.** Bei eingeschaltetem Terminal speichert Keplura die Originaldatei neuer Anhänge.
Sie liegt schreibgeschützt unter `/home/user/uploads/<id>-<name>`. Für ältere Anhänge ohne
Original stellt das Terminal den Textauszug als `<name>.auszug.txt` mit Kennzeichnung bereit.
Wissensdaten gelangen nie in die Umgebung.

**Restrisiken (PO-Hinweis):**
- Inhalte im Terminal gelten als intern. Ein späterer Aufruf eines externen Werkzeugs mit
  solchen Inhalten braucht die Offenlegungsbestätigung nach TU-04c.
- Sind Paketquellen freigegeben, können Daten an diese Dienste abfließen, z. B. als Paketname,
  Upload in ein fremdes Konto oder über gemeinsame CDNs (Domain Fronting, wie bei TU-06f). Das gilt auch für Anhang- oder Wissensinhalte, die das Modell in Befehle
  schreibt. Die Offenlegungsbestätigung greift dort nicht, weil das Terminal als internes Ziel
  gilt. Paketquellen nur für vertrauenswürdige, exakt benannte Hosts freigeben.
- Nach dem Löschen eines einzelnen Anhangs können bereits erzeugte Dateien seinen Inhalt bis zur
  normalen Frist enthalten.

**Folgen der Standardwerte (PO-Hinweis):**
- Mit 16 Slots können höchstens 4 Orgs den Pool vollständig belegen.
- Wer 2 Terminal-Chats hat, löscht einen, bevor ein dritter eine Umgebung bekommt.
- Volumes werden nie automatisch verdrängt.

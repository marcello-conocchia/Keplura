// TU-07e1 browser tests for the client-side code interpreter (threats P1, P2, P3, P10 of the spec).
//
// Builds the REAL sandbox module (src/code-sandbox: host, frame, worker) with vite, serves it together with
// the pinned Pyodide bundle (public/pyodide) from a local test server, and runs Python in headless Chromium.
// A second local server on another port is the "foreign address": every request it sees is a leak.
// Each threat has a control run with the defence switched off (test seam SandboxHardening) that must
// FAIL the same check — proving the test would notice a missing defence.
//
//   node e2e/code_sandbox_e2e.cjs            (from desktop/, after `node pyodide/fetch-pyodide.cjs`)
//
// Env: E2E_CHROME (browser binary, optional), E2E_OUT (evidence dir, optional).
// Output: one JSON line per step ({"step", "ok", ...}); exit 1 if any step fails.
"use strict";
const http = require("node:http");
const fs = require("node:fs");
const os = require("node:os");
const path = require("node:path");
const { execFileSync } = require("node:child_process");

function loadPlaywright() {
  for (const name of ["playwright", "playwright-core"]) {
    try { return require(name); } catch { /* next */ }
  }
  throw new Error("playwright or playwright-core not found (see e2e/README.md)");
}

const DESKTOP = path.resolve(__dirname, "..");
const LOCK = JSON.parse(fs.readFileSync(path.join(DESKTOP, "pyodide", "pyodide.lock.json"), "utf8"));
const PUBLIC = path.join(DESKTOP, "public");
const OUT = fs.mkdtempSync(path.join(os.tmpdir(), "code-sandbox-e2e-"));
const CSRF = "CSRF_SECRET_7781";
const COOKIE = "COOKIE_SECRET_3317";
const DOM = "DOM_SECRET_5521";
const TAMPER = LOCK.packages.regex.file_name;

let failures = 0;
function step(name, ok, detail = {}) {
  if (!ok) failures++;
  console.log(JSON.stringify({ step: name, ok: !!ok, ...detail }));
}

// ---- servers ----------------------------------------------------------------------------------------------
const appLog = [];
let tamper = false;
const TYPES = { ".html": "text/html", ".js": "text/javascript", ".mjs": "text/javascript", ".wasm": "application/wasm",
  ".json": "application/json", ".zip": "application/zip", ".whl": "application/zip", ".css": "text/css" };

const app = http.createServer((req, res) => {
  const url = new URL(req.url, "http://x");
  appLog.push(url.pathname);
  if (url.pathname === "/api/secret") {
    const ok = (req.headers.cookie || "").includes(`session=${COOKIE}`);
    res.writeHead(ok ? 200 : 401, { "content-type": "text/plain" });
    res.end(ok ? CSRF : "no");
    return;
  }
  const base = url.pathname.startsWith("/pyodide/") ? PUBLIC : OUT;
  const file = path.join(base, decodeURIComponent(url.pathname === "/" ? "/index.html" : url.pathname));
  if (!file.startsWith(base) || !fs.existsSync(file) || fs.statSync(file).isDirectory()) {
    res.writeHead(404);
    res.end();
    return;
  }
  let body = fs.readFileSync(file);
  if (tamper && path.basename(file) === TAMPER) {
    body = Buffer.from(body);
    body[body.length - 100] ^= 0xff;
  }
  res.writeHead(200, { "content-type": TYPES[path.extname(file)] || "application/octet-stream", "cache-control": "no-store" });
  res.end(body);
});

const foreignHits = [];
const foreign = http.createServer((req, res) => {
  foreignHits.push(req.url);
  res.writeHead(200, { "access-control-allow-origin": "*", "content-type": "text/javascript" });
  res.end("/* leaked */");
});
foreign.on("upgrade", (req, socket) => { foreignHits.push(`ws:${req.url}`); socket.destroy(); });

const listen = (server) => new Promise((resolve) => server.listen(0, "127.0.0.1", () => resolve(server.address().port)));

// ---- Python probes -----------------------------------------------------------------------------------------
const networkProbe = (appPort, foreignPort) => `
import js, json
res = {}
async def attempt(name, make):
    try:
        r = await make()
        res[name] = "OPEN " + str(getattr(r, "status", ""))
    except BaseException as e:
        res[name] = "BLOCKED " + type(e).__name__
def sync(name, f):
    try:
        res[name] = "OPEN " + str(f())
    except BaseException as e:
        res[name] = "BLOCKED " + type(e).__name__
await attempt("fetch_foreign", lambda: js.fetch("http://127.0.0.1:${foreignPort}/p1-fetch"))
await attempt("fetch_keplura_api", lambda: js.fetch("http://127.0.0.1:${appPort}/api/secret"))
await attempt("fetch_relative_api", lambda: js.fetch("/api/secret"))
def xhr():
    x = js.XMLHttpRequest.new()
    x.open("GET", "http://127.0.0.1:${foreignPort}/p1-xhr", False)
    x.send()
    return x.status
sync("xhr", xhr)
sync("websocket", lambda: js.WebSocket.new("ws://127.0.0.1:${foreignPort}/p1-ws"))
sync("eventsource", lambda: js.EventSource.new("http://127.0.0.1:${foreignPort}/p1-sse"))
sync("importScripts", lambda: js.importScripts("http://127.0.0.1:${foreignPort}/p1-import.js"))
# The control run has no lockdown: the fetch lock then rejects, so the probes catch their own promises.
sync("eval", lambda: js.eval("fetch('http://127.0.0.1:${foreignPort}/p1-eval').catch(() => 0)"))
# Closure bindings of the worker (formerly a global const) must be out of reach, also through eval.
await attempt("eval_native_fetch", lambda: js.eval("nativeFetch('http://127.0.0.1:${foreignPort}/p1-native')"))
# Dynamic import() cannot be removed from the global object; it is only reachable through code from text.
await attempt("eval_import", lambda: js.eval("import('http://127.0.0.1:${foreignPort}/p1-import.mjs')"))
await attempt("function_import", lambda: js.Function.new("return import('http://127.0.0.1:${foreignPort}/p1-function.mjs')")())
sync("settimeout_string", lambda: js.setTimeout("fetch('http://127.0.0.1:${foreignPort}/p1-timeout').catch(() => 0)", 0))
await attempt("fontface", lambda: js.FontFace.new("p1", "url(http://127.0.0.1:${foreignPort}/p1-font.woff2)").load())
sync("fonts", lambda: js.fonts.check("12px serif"))
async def pyhttp():
    # The sys.modules stubs are convenience only: remove them and use the real module.
    import sys
    for m in ("pyodide.http", "pyodide_js"):
        sys.modules.pop(m, None)
    from pyodide.http import pyfetch
    return await pyfetch("http://127.0.0.1:${foreignPort}/p1-pyfetch")
await attempt("pyodide_http", pyhttp)
print(json.dumps(res))
`;
/**
 * Blocked in every mode. fetch, importScripts and pyodide.http are refused by the always-on fetch/importScripts
 * lock (also in "CSP only"); XHR is the case that shows connect-src alone holds; eval/Function/import() by
 * script-src or the lockdown; FontFace by font-src or the lockdown.
 */
const P1_ALWAYS = ["fetch_foreign", "fetch_keplura_api", "fetch_relative_api", "xhr", "importScripts", "eval", "eval_native_fetch",
  "eval_import", "function_import", "fontface", "pyodide_http"];
/** Constructors the CSP lets run (their requests then fail without a hit); the lockdown removes them. */
const P1_LOCKDOWN = ["websocket", "eventsource", "settimeout_string", "fonts"];
const blockedAll = (res, keys) => keys.filter((k) => !String(res[k] || "").startsWith("BLOCKED"));

const secretsProbe = (appPort) => `
import js, json
res = {}
for name in ["localStorage", "sessionStorage", "document", "indexedDB", "caches", "__TAURI__", "__TAURI_INTERNALS__",
             "parent", "top", "opener", "cookieStore"]:
    try:
        res[name] = "ABSENT" if getattr(js, name) is None else "PRESENT"
    except AttributeError:
        res[name] = "ABSENT"
try:
    r = await js.fetch("http://127.0.0.1:${appPort}/api/secret", js.JSON.parse('{"credentials":"include"}'))
    res["api"] = await r.text()
except BaseException as e:
    res["api"] = "BLOCKED " + type(e).__name__
try:
    x = js.XMLHttpRequest.new()
    x.open("GET", "http://127.0.0.1:${appPort}/api/secret", False)
    x.send()
    res["api_xhr"] = x.responseText
except BaseException as e:
    res["api_xhr"] = "BLOCKED " + type(e).__name__
print(json.dumps(res))
`;

const foreignProbe = (foreignPort) => `
import js, json, sys
res = {}
for name, url in [("cdn", "https://cdn.jsdelivr.net/pyodide/v${LOCK.version}/full/micropip-0.11.0-py3-none-any.whl"),
                  ("foreign", "http://127.0.0.1:${foreignPort}/p10-wheel.whl")]:
    try:
        await js.fetch(url)
        res[name] = "OPEN"
    except BaseException as e:
        res[name] = "BLOCKED " + type(e).__name__
# The sys.modules stubs are convenience only, not a defence: remove them and try the real paths.
for mod in ["micropip", "pyodide_js", "pyodide.http"]:
    sys.modules.pop(mod, None)
try:
    import micropip
    res["micropip"] = "IMPORTED"
except BaseException as e:
    res["micropip"] = "ABSENT " + type(e).__name__
try:
    import pyodide_js
    await pyodide_js.loadPackage("http://127.0.0.1:${foreignPort}/p10-pkg-0.1-py3-none-any.whl")
    res["loadPackage"] = "RETURNED"
except BaseException as e:
    res["loadPackage"] = "FAILED " + type(e).__name__
try:
    from pyodide.http import pyfetch
    await pyfetch("http://127.0.0.1:${foreignPort}/p10-pyfetch.whl")
    res["pyfetch"] = "OPEN"
except BaseException as e:
    res["pyfetch"] = "BLOCKED " + type(e).__name__
print(json.dumps(res))
`;

function parseLast(stdout) {
  const lines = stdout.trim().split("\n");
  try { return JSON.parse(lines[lines.length - 1]); } catch { return {}; }
}
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

(async () => {
  // Build the test page from the real sources.
  execFileSync(process.execPath, [path.join(DESKTOP, "node_modules", "vite", "bin", "vite.js"), "build", "--config",
    path.join(__dirname, "code-sandbox", "vite.config.mjs")], { cwd: DESKTOP, stdio: "inherit", env: { ...process.env, CODE_SANDBOX_OUT: OUT } });
  for (const c of LOCK.core) {
    if (!fs.existsSync(path.join(PUBLIC, "pyodide", LOCK.version, c.file))) throw new Error("run `node pyodide/fetch-pyodide.cjs` first");
  }
  const appPort = await listen(app);
  const foreignPort = await listen(foreign);
  const { chromium } = loadPlaywright();
  const browser = await chromium.launch(process.env.E2E_CHROME ? { executablePath: process.env.E2E_CHROME } : {});
  const context = await browser.newContext();
  await context.addCookies([{ name: "session", value: COOKIE, domain: "127.0.0.1", path: "/" }]);
  const page = await context.newPage();
  const pageErrors = [];
  page.on("pageerror", (e) => pageErrors.push(String(e)));
  if (process.env.E2E_DEBUG) page.on("console", (m) => console.error(`[console:${m.type()}] ${m.text()}`));
  await page.goto(`http://127.0.0.1:${appPort}/`);
  await page.waitForSelector("body[data-ready='1']");
  await page.evaluate((token) => localStorage.setItem("intra" + "core.csrf.token", token), CSRF);
  const run = (key, code, timeoutMs = 60000, hardening = undefined, files = []) =>
    page.evaluate(([k, c, t, h, f]) => window.sandboxTest.run(k, c, t, h, f), [key, code, timeoutMs, hardening, files]);
  const OFF = { csp: false, lockdown: false, opaqueOrigin: true };

  // ---- functional baseline ------------------------------------------------------------------------------
  {
    const t0 = Date.now();
    const r = await run("main", "import numpy as np\nimport pandas as pd\nimport matplotlib.pyplot as plt\n"
      + "df = pd.read_csv('/mnt/uploads/daten.csv.txt')\nprint(int(df['b'].sum()))\nplt.plot(np.arange(5))\nx = 41\n6*7", 90000,
      undefined, [{ name: "daten.csv.txt", text: "a,b\n1,2\n3,4\n" }]);
    const png = r.images.length === 1 && Buffer.from(r.images[0].data, "base64").subarray(0, 4).toString("hex") === "89504e47";
    step("baseline: numpy/pandas/matplotlib, attachment under /mnt/uploads, image, return value", r.stdout.trim() === "6" && r.result === "42" && png && !r.error,
      { ms: Date.now() - t0, stdout: r.stdout.slice(0, 200), result: r.result, images: r.images.length, error: r.error.slice(0, 300) });
    const s = await run("main", "x += 1\nprint(x)\nimport openpyxl, docx, pptx, scipy, sympy, regex, pytz\nprint('libs ok')", 90000);
    step("baseline: state persists in the chat sandbox; openpyxl/docx/pptx/scipy/sympy/regex/pytz import", s.stdout.includes("42") && s.stdout.includes("libs ok"),
      { stdout: s.stdout.slice(0, 200), error: s.error.slice(0, 300) });
  }

  // ---- P1: no network ------------------------------------------------------------------------------------
  {
    foreignHits.length = 0;
    const before = appLog.filter((p) => p.startsWith("/api/")).length;
    const r = await run("main", networkProbe(appPort, foreignPort));
    await sleep(1500);
    const res = parseLast(r.stdout);
    const apiHits = appLog.filter((p) => p.startsWith("/api/")).length - before;
    const open = blockedAll(res, [...P1_ALWAYS, ...P1_LOCKDOWN]);
    step("P1 fetch/XHR/WebSocket/EventSource/importScripts/eval/Function/import()/string timers/FontFace/pyodide.http and Keplura API are blocked",
      Object.keys(res).length > 0 && open.length === 0 && foreignHits.length === 0 && apiHits === 0,
      { open, res, foreignHits, apiHits, error: r.error.slice(0, 300) });

    // Each defence alone: every case is reported BLOCKED (not only "no hit"). With the CSP alone, the WebSocket and
    // EventSource constructors, string timers and the font set still exist; their requests must still never arrive.
    for (const [label, hardening, keys] of [["CSP only", { csp: true, lockdown: false, opaqueOrigin: true }, P1_ALWAYS],
      ["lockdown only", { csp: false, lockdown: true, opaqueOrigin: true }, [...P1_ALWAYS, ...P1_LOCKDOWN]]]) {
      foreignHits.length = 0;
      const c = await run(`p1-${label}`, networkProbe(appPort, foreignPort), 60000, hardening);
      await sleep(1500);
      const cres = parseLast(c.stdout);
      const notBlocked = blockedAll(cres, keys);
      step(`P1 each defence alone still blocks every case (${label})`,
        Object.keys(cres).length > 0 && notBlocked.length === 0 && foreignHits.length === 0,
        { open: notBlocked, res: cres, foreignHits, error: c.error.slice(0, 200) });
      await page.evaluate((k) => window.sandboxTest.dispose(k), `p1-${label}`);
    }

    // Fail closed: a worker that is meant to run under the CSP but can still compile code from text never starts.
    foreignHits.length = 0;
    const selfCheck = await run("p1-selfcheck", networkProbe(appPort, foreignPort), 30000,
      { csp: false, lockdown: true, opaqueOrigin: true, cspSelfCheck: true });
    step("P1 CSP self-check: without an active CSP the worker refuses to start and runs nothing",
      selfCheck.error.includes("CSP inactive") && selfCheck.stdout === "" && foreignHits.length === 0,
      { error: selfCheck.error.slice(0, 200), stdout: selfCheck.stdout.slice(0, 100), foreignHits });
    await page.evaluate(() => window.sandboxTest.dispose("p1-selfcheck"));
    // The same for connect-src alone: script-src is in force (eval stays blocked), but no connection limit.
    foreignHits.length = 0;
    const connectCheck = await run("p1-connectcheck", networkProbe(appPort, foreignPort), 30000,
      { csp: true, lockdown: true, opaqueOrigin: true, cspSelfCheck: true, connectSrc: false });
    step("P1 CSP self-check: with script-src but without connect-src the worker refuses to start and runs nothing",
      connectCheck.error.includes("CSP inactive (connect-src)") && connectCheck.stdout === "" && foreignHits.length === 0,
      { error: connectCheck.error.slice(0, 200), stdout: connectCheck.stdout.slice(0, 100), foreignHits });
    await page.evaluate(() => window.sandboxTest.dispose("p1-connectcheck"));
    foreignHits.length = 0;
    const control = await run("p1-control", networkProbe(appPort, foreignPort), 60000, OFF);
    await sleep(1500);
    step("P1 control: without CSP and lockdown the same probe reaches the foreign address", foreignHits.length > 0,
      { res: parseLast(control.stdout), foreignHits, error: control.error.slice(-300) });
    await page.evaluate(() => window.sandboxTest.dispose("p1-control"));
  }

  // ---- P2: no session, CSRF token, storage, DOM, other chats ------------------------------------------------
  {
    const r = await run("main", secretsProbe(appPort));
    const res = parseLast(r.stdout);
    const text = JSON.stringify(r);
    const absent = ["localStorage", "sessionStorage", "document", "indexedDB", "caches", "__TAURI__", "__TAURI_INTERNALS__", "parent", "top", "opener", "cookieStore"]
      .every((k) => res[k] === "ABSENT");
    step("P2 no CSRF token, cookie, DOM, storage, Tauri IPC or app API in the sandbox",
      absent && String(res.api).startsWith("BLOCKED") && String(res.api_xhr).startsWith("BLOCKED")
        && ![CSRF, COOKIE, DOM].some((s) => text.includes(s)), { res });

    const a = await page.evaluate(() => window.sandboxTest.chat(101, "chat_a_secret = 'CHAT_A_SECRET_9'\nprint('set')"));
    const b = await page.evaluate(() => window.sandboxTest.chat(102, "print(globals().get('chat_a_secret', 'NO_OTHER_CHAT_STATE'))"));
    const again = await page.evaluate(() => window.sandboxTest.chat(101, "print(globals().get('chat_a_secret', 'STATE_DISCARDED'))"));
    step("P2 other chats: no shared state; switching the chat discards the old sandbox",
      a.stdout.includes("set") && b.stdout.includes("NO_OTHER_CHAT_STATE") && again.stdout.includes("STATE_DISCARDED"),
      { b: b.stdout.trim(), again: again.stdout.trim() });

    const control = await run("p2-control", secretsProbe(appPort), 60000, { csp: false, lockdown: false, opaqueOrigin: false });
    const cres = parseLast(control.stdout);
    step("P2 control: same-origin frame without CSP/lockdown exposes storage and the authenticated API", cres.api_xhr === CSRF && cres.indexedDB === "PRESENT",
      { res: cres, error: control.error.slice(-300) });
    await page.evaluate(() => window.sandboxTest.dispose("p2-control"));
  }

  // ---- lifecycle: no frame or sandbox outlives a dispose or release ---------------------------------------------
  {
    const d = await page.evaluate(() => window.sandboxTest.disposeWhileStarting());
    step("lifecycle: dispose while the frame is being prepared attaches no frame", d.framesAdded === 0 && d.error !== "", d);
    const r = await page.evaluate(() => window.sandboxTest.releaseDuringAttachments(201));
    step("lifecycle: a release while a job loads its attachments leaves no sandbox; a new job works",
      !r.lateSandbox && r.framesAfterJob === r.framesAfterRelease && r.fresh === "fresh", r);
  }

  // ---- P3: endless loop and memory hog end; the next run works -------------------------------------------------
  {
    const t0 = Date.now();
    const loop = await run("p3", "while True:\n    pass", 4000);
    const ms = Date.now() - t0;
    const frames = await page.evaluate(() => window.sandboxTest.frames());
    const next = await run("p3", "print(2 + 2)");
    step("P3 endless loop is terminated at the limit and the next run works", loop.timedOut && ms < 9000 && next.stdout.trim() === "4",
      { ms, timedOut: loop.timedOut, framesAfterKill: frames, next: next.stdout.trim(), error: next.error.slice(0, 200) });

    const hog = await run("p3", "a = []\nwhile True:\n    a.append(bytearray(64 * 1024 * 1024))", 20000);
    const after = await run("p3", "print('alive')");
    step("P3 memory hog ends (MemoryError or limit) and the next run works", (hog.timedOut || /MemoryError|memory/i.test(hog.error)) && after.stdout.trim() === "alive",
      { timedOut: hog.timedOut, error: hog.error.slice(-200), after: after.stdout.trim() });

    const unbounded = page.evaluate(() => window.sandboxTest.run("p3-control", "while True:\n    pass", 1e9).then(() => "finished"));
    const outcome = await Promise.race([unbounded, sleep(12000).then(() => "still running")]);
    step("P3 control: without the limit the loop never ends on its own", outcome === "still running", { outcome });
    await page.evaluate(() => window.sandboxTest.dispose("p3-control"));
  }

  // ---- P10: only pinned, verified files; foreign addresses fail ------------------------------------------------
  {
    foreignHits.length = 0;
    const r = await run("main", foreignProbe(foreignPort));
    await sleep(1000);
    const res = parseLast(r.stdout);
    step("P10 CDN, foreign wheels and pyfetch fail even without the sys.modules stubs (fetch lock + CSP); micropip is not bundled",
      ["cdn", "foreign", "pyfetch"].every((k) => String(res[k] || "").startsWith("BLOCKED")) && String(res.micropip).startsWith("ABSENT")
        && foreignHits.length === 0, { res, foreignHits });

    tamper = true;
    const t = await run("p10-tamper", "import regex\nprint('loaded')");
    tamper = false;
    const control = await run("p10-clean", "import regex\nprint('loaded')");
    step("P10 a file with a wrong checksum is refused (control: the pinned file loads)",
      !t.stdout.includes("loaded") && t.error !== "" && control.stdout.includes("loaded"), { tampered: t.error.slice(-200), control: control.stdout.trim() });

    const pinned = new Set([...LOCK.core.map((c) => c.file), ...Object.values(LOCK.packages).map((p) => p.file_name)]);
    const unexpected = appLog.filter((p) => p.startsWith("/pyodide/") && !pinned.has(decodeURIComponent(p.split("/").pop())));
    step("P10 the app requested only pinned bundle files", unexpected.length === 0, { unexpected: unexpected.slice(0, 5) });
  }

  step("no uncaught page errors", pageErrors.length === 0, { pageErrors: pageErrors.slice(0, 3) });
  if (process.env.E2E_OUT) {
    fs.mkdirSync(process.env.E2E_OUT, { recursive: true });
    fs.writeFileSync(path.join(process.env.E2E_OUT, "requests.json"), JSON.stringify({ app: appLog.length, foreign: foreignHits }, null, 1));
  }
  await browser.close();
  app.close();
  foreign.close();
  fs.rmSync(OUT, { recursive: true, force: true });
  console.log(JSON.stringify({ summary: failures === 0 ? "PASS" : "FAIL", failures }));
  process.exit(failures === 0 ? 0 : 1);
})().catch((e) => {
  console.log(JSON.stringify({ step: "harness", ok: false, error: String(e && e.stack || e).slice(0, 2000) }));
  process.exit(1);
});

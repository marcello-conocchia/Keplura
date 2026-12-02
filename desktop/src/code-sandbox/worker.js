// TU-07e1: Pyodide worker. Runs inside the sandboxed frame (opaque origin) and inherits its CSP
// (connect-src 'none', scripts only from blob:, 'wasm-unsafe-eval'). On top of that every network API is
// removed before Pyodide loads; `fetch` only answers pinned bundle files, which the app verifies by sha256.
// No session, CSRF token, DOM, Tauri IPC or app storage exists here.
const BASE = "https://pyodide.invalid/__VERSION__/";
const MAX_OUTPUT = 16000;
const MAX_IMAGES = 4;
const MAX_IMAGE_BYTES = 2 * 1024 * 1024;

const post = self.postMessage.bind(self);
const waiting = new Map();
let seq = 0;

function asset(name) {
  return new Promise((resolve, reject) => {
    const id = ++seq;
    waiting.set(id, { resolve, reject });
    post({ type: "asset", id, name });
  });
}

const TYPES = { wasm: "application/wasm", mjs: "text/javascript", js: "text/javascript", json: "application/json" };

const LOCKDOWN = __LOCKDOWN__;
const nativeFetch = self.fetch;

async function bundleFetch(input, init) {
  const raw = typeof input === "string" ? input : input instanceof URL ? input.href : input && input.url;
  let url;
  try { url = new URL(String(raw), BASE); } catch { throw new TypeError("Netzwerkzugriff ist in der Sandbox nicht erlaubt."); }
  if (url.origin !== new URL(BASE).origin || !url.pathname.startsWith(new URL(BASE).pathname) || url.search || url.hash) {
    // Only the browser tests' control runs (lockdown off) ever reach the native fetch.
    if (!LOCKDOWN) return nativeFetch.call(self, input, init);
    throw new TypeError("Netzwerkzugriff ist in der Sandbox nicht erlaubt.");
  }
  const name = url.pathname.slice(new URL(BASE).pathname.length);
  const data = await asset(name);
  const ext = name.slice(name.lastIndexOf(".") + 1);
  return new Response(data, { status: 200, headers: { "content-type": TYPES[ext] || "application/octet-stream" } });
}

// ---- lockdown (before anything else can run) --------------------------------------------------------------
// The bundle channel replaces fetch in every case (Pyodide loads through it).
function lock(name, value) {
  try { delete self[name]; } catch { /* not configurable */ }
  try { Object.defineProperty(self, name, { value, writable: false, configurable: false, enumerable: false }); } catch { /* ignore */ }
}
lock("fetch", bundleFetch);
// Pyodide refuses classic workers; a worker without importScripts counts as a module worker for it.
lock("importScripts", undefined);
if (LOCKDOWN) {
  for (const name of ["XMLHttpRequest", "WebSocket", "WebSocketStream", "EventSource", "WebTransport", "BroadcastChannel",
    "indexedDB", "caches", "Worker", "SharedWorker", "RTCPeerConnection", "RTCDataChannel", "fetchLater"]) lock(name, undefined);
  try { Object.defineProperty(WorkerNavigator.prototype, "sendBeacon", { value: undefined }); } catch { /* absent */ }
}

// ---- Pyodide ------------------------------------------------------------------------------------------------
let pyodide = null;
let lockFile = null;
let stdout = "";
let stderr = "";

function append(current, text, other) {
  const room = MAX_OUTPUT - current.length - other.length;
  if (room <= 0) return current;
  return current + (text.length > room ? text.slice(0, room) : text);
}

async function importBundle(name) {
  const response = await bundleFetch(BASE + name);
  const url = URL.createObjectURL(new Blob([await response.arrayBuffer()], { type: "text/javascript" }));
  try { return await import(url); } finally { URL.revokeObjectURL(url); }
}

async function boot() {
  if (pyodide) return pyodide;
  const { loadPyodide } = await importBundle("pyodide.mjs");
  const asm = await importBundle("pyodide.asm.mjs");
  pyodide = await loadPyodide({
    indexURL: BASE,
    packageBaseUrl: BASE,
    stdLibURL: BASE + "python_stdlib.zip",
    lockFileContents: lockFile,
    createPyodideModule: asm.default,
    fullStdLib: false,
    env: { HOME: "/home/pyodide", MPLBACKEND: "Agg" },
    stdout: (line) => { stdout = append(stdout, line + "\n", stderr); },
    stderr: (line) => { stderr = append(stderr, line + "\n", stdout); },
  });
  // Without these the package loader would print to the console on every run.
  pyodide.setDebug && pyodide.setDebug(false);
  pyodide.runPython(`
import sys as _sys
for _m in ("pyodide.http", "pyodide_js", "micropip"):
    _sys.modules[_m] = None
del _sys, _m
`);
  return pyodide;
}

const COLLECT = `
def __keplura_figures():
    import sys, io, base64
    if "matplotlib.pyplot" not in sys.modules:
        return []
    import matplotlib.pyplot as plt
    out = []
    for num in plt.get_fignums():
        buf = io.BytesIO()
        plt.figure(num).savefig(buf, format="png", dpi=100)
        out.append(base64.b64encode(buf.getvalue()).decode("ascii"))
    plt.close("all")
    return out
__keplura_figures()
`;

function safeName(name) {
  const cleaned = String(name).replace(/[\\/\0]/g, "_").replace(/^\.+/, "_").slice(0, 200);
  return cleaned || "anhang.txt";
}

async function run(job) {
  stdout = "";
  stderr = "";
  const reply = { type: "result", jobId: job.jobId, stdout: "", stderr: "", result: "", error: "", images: [] };
  try {
    const py = await boot();
    py.FS.mkdirTree("/mnt/uploads");
    for (const entry of py.FS.readdir("/mnt/uploads")) {
      if (entry !== "." && entry !== "..") py.FS.unlink("/mnt/uploads/" + entry);
    }
    for (const file of job.files || []) py.FS.writeFile("/mnt/uploads/" + safeName(file.name), file.text);
    await py.loadPackagesFromImports(job.code, { messageCallback: () => {}, errorCallback: () => {} });
    const value = await py.runPythonAsync(job.code);
    if (value !== undefined && value !== null) {
      reply.result = typeof value === "object" && value.toString ? value.toString() : String(value);
      if (value && typeof value.destroy === "function") value.destroy();
    }
  } catch (e) {
    reply.error = String(e && e.message ? e.message : e).slice(-4000);
  }
  try {
    if (pyodide) {
      const figures = pyodide.runPython(COLLECT);
      const list = figures.toJs();
      figures.destroy();
      for (const data of list.slice(0, MAX_IMAGES)) {
        if (data.length <= Math.ceil(MAX_IMAGE_BYTES / 3) * 4) reply.images.push({ mediaType: "image/png", data });
      }
    }
  } catch { /* no figures */ }
  reply.stdout = stdout;
  reply.stderr = stderr;
  post(reply);
}

self.onmessage = (event) => {
  const m = event.data;
  if (!m || typeof m !== "object") return;
  if (m.type === "asset-data" || m.type === "asset-error") {
    const w = waiting.get(m.id);
    if (!w) return;
    waiting.delete(m.id);
    if (m.type === "asset-data") w.resolve(m.data); else w.reject(new TypeError("Datei ist nicht Teil des Pakets: " + m.name));
  } else if (m.type === "init") {
    lockFile = m.lockFile;
    post({ type: "ready" });
  } else if (m.type === "run") {
    void run(m);
  }
};

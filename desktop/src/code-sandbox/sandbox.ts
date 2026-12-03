// TU-07e1: client-side code interpreter host. One sandbox per open chat: a hidden iframe with
// sandbox="allow-scripts" (opaque origin: no cookies, no app storage, no DOM access to the app, no Tauri IPC)
// whose CSP forbids every connection; inside it a Pyodide worker. The app hands the worker only pinned bundle
// files after checking their sha256, plus the code and the chat's attachment texts. A run that exceeds its time
// limit destroys the frame (and with it the worker); the next run starts a fresh one.
import manifest from "../../pyodide/pyodide.lock.json";
import frameSource from "./frame.js?raw";
import workerSource from "./worker.js?raw";

export interface SandboxFile { name: string; text: string }
export interface SandboxImage { mediaType: "image/png"; data: string }
export interface SandboxResult {
  stdout: string;
  stderr: string;
  result: string;
  error: string;
  images: SandboxImage[];
  /** The run hit its time limit; the worker was terminated. */
  timedOut: boolean;
}

interface PinnedPackage {
  version: string; file_name: string; sha256: string; size: number; depends: string[]; imports: string[];
  package_type: string; install_dir: string; source: string;
}
interface Manifest {
  version: string;
  info: Record<string, string>;
  core: { file: string; sha256: string; size: number }[];
  packages: Record<string, PinnedPackage>;
}

const LOCK = manifest as unknown as Manifest;
export const PYODIDE_VERSION = LOCK.version;
export const MAX_OUTPUT = 16000;
const MAX_FILES = 20;
const MAX_FILE_CHARS = 64_000;

/** Every file the sandbox may ask for, with its pinned checksum. */
const PINNED = new Map<string, string>([
  ...LOCK.core.map((c) => [c.file, c.sha256] as [string, string]),
  ...Object.values(LOCK.packages).map((p) => [p.file_name, p.sha256] as [string, string]),
]);

/** The pyodide-lock.json the worker loads packages from: only the pinned closure. */
export function lockFileContents(): object {
  const packages: Record<string, object> = {};
  for (const [name, p] of Object.entries(LOCK.packages)) {
    packages[name] = { name, version: p.version, file_name: p.file_name, install_dir: p.install_dir, sha256: p.sha256,
      package_type: p.package_type, imports: p.imports, depends: p.depends, unvendored_tests: false, tool: {} };
  }
  return { info: LOCK.info, packages };
}

async function sha256Hex(data: ArrayBuffer | Uint8Array): Promise<string> {
  if (!globalThis.crypto?.subtle) throw new Error("Für den Code-Interpreter ist eine sichere Verbindung (HTTPS) nötig.");
  const digest = await crypto.subtle.digest("SHA-256", data as BufferSource);
  return Array.from(new Uint8Array(digest), (b) => b.toString(16).padStart(2, "0")).join("");
}

async function base64Sha256(text: string): Promise<string> {
  if (!globalThis.crypto?.subtle) throw new Error("Für den Code-Interpreter ist eine sichere Verbindung (HTTPS) nötig.");
  const digest = new Uint8Array(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(text)));
  let binary = "";
  for (const b of digest) binary += String.fromCharCode(b);
  return btoa(binary);
}

/** Where the bundle is served: next to the app (Tauri asset protocol or the server's web bundle). */
function bundleUrl(name: string): string {
  return new URL(`${import.meta.env.BASE_URL}pyodide/${LOCK.version}/${encodeURIComponent(name)}`, document.baseURI).href;
}

/** Fetches one pinned file and refuses it unless its sha256 matches the pinned value. */
async function pinnedAsset(name: string): Promise<ArrayBuffer> {
  const expected = PINNED.get(name);
  if (!expected) throw new Error(`not pinned: ${name}`);
  const response = await fetch(bundleUrl(name), { cache: "force-cache" });
  if (!response.ok) throw new Error(`missing: ${name}`);
  const data = await response.arrayBuffer();
  if ((await sha256Hex(data)) !== expected) throw new Error(`checksum mismatch: ${name}`);
  return data;
}

/**
 * Test seam for the browser tests' control runs; production always uses the defaults. `cspSelfCheck`
 * (default: `csp`) makes the worker refuse to start when its CSP is not in force. `connectSrc: false` keeps
 * the CSP but without any connection limit (no `default-src`/`connect-src`), to test that self-check alone.
 */
export interface SandboxHardening { csp: boolean; lockdown: boolean; opaqueOrigin: boolean; cspSelfCheck?: boolean; connectSrc?: boolean }
const HARDENED: SandboxHardening = { csp: true, lockdown: true, opaqueOrigin: true, cspSelfCheck: true, connectSrc: true };

export const SANDBOX_CSP = "default-src 'none'; script-src 'SCRIPT_HASH' blob: 'wasm-unsafe-eval'; worker-src blob:; "
  + "connect-src 'none'; img-src 'none'; style-src 'none'; font-src 'none'; media-src 'none'; frame-src 'none'; "
  + "form-action 'none'; base-uri 'none'";

/** The HTML parser turns CRLF into LF, so the hash must cover LF text (Windows checkouts have CRLF). */
const FRAME_SOURCE = frameSource.replace(/\r\n?/g, "\n");

async function frameDocument(hardening: SandboxHardening): Promise<string> {
  let csp = SANDBOX_CSP.replace("SCRIPT_HASH", `sha256-${await base64Sha256(FRAME_SOURCE)}`);
  if (hardening.connectSrc === false) csp = csp.replace("default-src 'none'; ", "").replace("connect-src 'none'; ", "");
  const meta = hardening.csp ? `<meta http-equiv="Content-Security-Policy" content="${csp}">` : "";
  return `<!doctype html><html><head><meta charset="utf-8">${meta}</head><body><script>${FRAME_SOURCE}</script></body></html>`;
}

type Pending = { jobId: number; resolve: (r: SandboxResult) => void; timer: ReturnType<typeof setTimeout> };

/** One network-less Python environment. State (variables, imports) persists between runs until disposed. */
export class CodeSandbox {
  private frame: HTMLIFrameElement | null = null;
  private ready: Promise<void> | null = null;
  private pending: Pending | null = null;
  private seq = 0;
  /** Counts destroy()/dispose(); a start that was overtaken by one attaches nothing. */
  private epoch = 0;
  private readonly onMessage = (event: MessageEvent) => this.handle(event);

  constructor(private readonly hardening: SandboxHardening = HARDENED) {}

  /** Runs code; never rejects. Resolves with timedOut=true when the limit was hit (the worker is gone then). */
  async run(code: string, files: SandboxFile[], timeoutMs: number): Promise<SandboxResult> {
    if (this.pending) return failed("Es läuft bereits eine Ausführung.");
    const jobId = ++this.seq;
    return new Promise<SandboxResult>((resolve) => {
      const timer = setTimeout(() => {
        if (this.pending?.jobId !== jobId) return;
        this.pending = null;
        this.destroy();
        resolve({ ...failed("Zeitlimit überschritten. Die Ausführung wurde beendet."), timedOut: true });
      }, timeoutMs);
      this.pending = { jobId, resolve, timer };
      this.start().then(() => {
        if (this.pending?.jobId !== jobId) return;
        const bounded = files.slice(0, MAX_FILES).map((f) => ({ name: f.name, text: f.text.slice(0, MAX_FILE_CHARS) }));
        this.post({ type: "run", jobId, code, files: bounded });
      }).catch((e: unknown) => this.finish(jobId, failed(e instanceof Error ? e.message : String(e))));
    });
  }

  dispose(): void {
    if (this.pending) this.finish(this.pending.jobId, failed("Die Ausführung wurde abgebrochen."));
    this.destroy();
  }

  private finish(jobId: number, result: SandboxResult) {
    const p = this.pending;
    if (!p || p.jobId !== jobId) return;
    clearTimeout(p.timer);
    this.pending = null;
    p.resolve(result);
  }

  private destroy() {
    this.epoch++;
    window.removeEventListener("message", this.onMessage);
    this.frame?.remove();
    this.frame = null;
    this.ready = null;
  }

  private post(message: object, transfer: Transferable[] = []) {
    this.frame?.contentWindow?.postMessage(message, "*", transfer);
  }

  private readyResolve: (() => void) | null = null;

  private start(): Promise<void> {
    if (this.ready) return this.ready;
    const epoch = this.epoch;
    let reject: (e: Error) => void = () => {};
    this.ready = new Promise<void>((resolve, rej) => {
      this.readyResolve = resolve;
      reject = rej;
    });
    void (async () => {
      try {
        const frame = document.createElement("iframe");
        frame.setAttribute("sandbox", this.hardening.opaqueOrigin ? "allow-scripts" : "allow-scripts allow-same-origin");
        frame.setAttribute("aria-hidden", "true");
        frame.setAttribute("tabindex", "-1");
        frame.style.cssText = "position:absolute;width:0;height:0;border:0;visibility:hidden";
        frame.srcdoc = await frameDocument(this.hardening);
        // Disposed (or timed out) while the document was prepared: attach no frame and no listener.
        if (epoch !== this.epoch) throw new Error("Die Ausführung wurde abgebrochen.");
        window.addEventListener("message", this.onMessage);
        this.frame = frame;
        document.body.appendChild(frame);
      } catch (e) {
        reject(e instanceof Error ? e : new Error(String(e)));
      }
    })();
    return this.ready;
  }

  private handle(event: MessageEvent) {
    if (!this.frame || event.source !== this.frame.contentWindow) return;
    const m = event.data as { type?: string; [k: string]: unknown } | null;
    if (!m || typeof m !== "object") return;
    switch (m.type) {
      case "frame-ready": {
        const source = workerSource.replace("__VERSION__", LOCK.version)
          .replace("__LOCKDOWN__", this.hardening.lockdown ? "true" : "false")
          .replace("__REQUIRE_CSP__", (this.hardening.cspSelfCheck ?? this.hardening.csp) ? "true" : "false");
        this.post({ type: "start", source });
        this.post({ type: "init", lockFile: lockFileContents() });
        return;
      }
      case "ready":
        this.readyResolve?.();
        return;
      case "asset": {
        const id = m.id, name = String(m.name ?? "");
        pinnedAsset(name).then(
          (data) => this.post({ type: "asset-data", id, name, data }, [data]),
          () => this.post({ type: "asset-error", id, name }),
        );
        return;
      }
      case "crashed":
        if (this.pending) this.finish(this.pending.jobId, failed(String(m.message ?? "Die Sandbox ist abgestürzt.")));
        this.destroy();
        return;
      case "result": {
        const jobId = Number(m.jobId);
        this.finish(jobId, {
          stdout: text(m.stdout, MAX_OUTPUT),
          stderr: text(m.stderr, MAX_OUTPUT),
          result: text(m.result, 1000),
          error: text(m.error, 4000),
          images: images(m.images),
          timedOut: false,
        });
        return;
      }
    }
  }
}

function failed(error: string): SandboxResult {
  return { stdout: "", stderr: "", result: "", error, images: [], timedOut: false };
}

function text(value: unknown, max: number): string {
  return typeof value === "string" ? value.slice(0, max) : "";
}

function images(value: unknown): SandboxImage[] {
  if (!Array.isArray(value)) return [];
  return value.filter((i): i is SandboxImage => !!i && typeof i === "object" && (i as SandboxImage).mediaType === "image/png"
    && typeof (i as SandboxImage).data === "string" && /^[A-Za-z0-9+/=]+$/.test((i as SandboxImage).data)).slice(0, 4);
}

/** One sandbox per open chat; switching the chat (or leaving the chat view) discards the old one. */
let current: { conversationId: number; sandbox: CodeSandbox } | null = null;
/** Counts releases: a job that waited across one must not bring a sandbox back. */
let releases = 0;

export function sandboxFor(conversationId: number): CodeSandbox {
  if (current?.conversationId === conversationId) return current.sandbox;
  current?.sandbox.dispose();
  current = { conversationId, sandbox: new CodeSandbox() };
  return current.sandbox;
}

/**
 * Taken before a job awaits anything (attachments): {@link SandboxLease.sandbox} returns null when the chat
 * was switched, the view left or the session ended in between, so no sandbox outlives a release.
 */
export interface SandboxLease { sandbox(): CodeSandbox | null }

export function leaseSandbox(conversationId: number): SandboxLease {
  const at = releases;
  return { sandbox: () => (releases === at ? sandboxFor(conversationId) : null) };
}

export function releaseSandbox(conversationId?: number): void {
  // Counted even without a matching sandbox: a job of that chat may still be loading its attachments.
  releases++;
  if (!current || (conversationId !== undefined && current.conversationId !== conversationId)) return;
  current.sandbox.dispose();
  current = null;
}

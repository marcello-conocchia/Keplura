#!/usr/bin/env node
// TU-07e1: places the pinned Pyodide bundle (pyodide.lock.json) into public/pyodide/<version>/ so it ships
// inside the app and the server's web bundle. Nothing is ever loaded from a CDN at runtime.
//
//   node pyodide/fetch-pyodide.cjs           download (cached), verify every sha256, copy into public/
//   node pyodide/fetch-pyodide.cjs --check   build check (P10): files present with pinned checksums, no extra
//                                            files, and no external URL in the sandbox sources
//
// Cache: $KEPLURA_PYODIDE_CACHE or desktop/pyodide/.cache (gitignored). Needs `tar` with bzip2 support.
"use strict";
const fs = require("node:fs");
const path = require("node:path");
const crypto = require("node:crypto");
const { execFileSync } = require("node:child_process");

const ROOT = path.resolve(__dirname, "..");
const LOCK = JSON.parse(fs.readFileSync(path.join(__dirname, "pyodide.lock.json"), "utf8"));
const OUT = path.join(ROOT, "public", "pyodide", LOCK.version);
const CACHE = process.env.KEPLURA_PYODIDE_CACHE || path.join(__dirname, ".cache");
const SANDBOX_SRC = path.join(ROOT, "src", "code-sandbox");
/** The only absolute URL the sandbox knows: a reserved name that never resolves (RFC 6761). */
const SENTINEL = "https://pyodide.invalid/";

const sha256 = (file) => crypto.createHash("sha256").update(fs.readFileSync(file)).digest("hex");
const expected = () => [
  ...LOCK.core.map((c) => ({ name: c.file, sha256: c.sha256, size: c.size, from: "archive" })),
  ...Object.values(LOCK.packages).map((p) => ({ name: p.file_name, sha256: p.sha256, size: p.size,
    from: p.source === "release" ? "archive" : p.source })),
];

function fail(message) {
  console.error(`pyodide: ${message}`);
  process.exit(1);
}

function verify(file, entry) {
  if (!fs.existsSync(file)) return `${entry.name} missing`;
  const actual = sha256(file);
  return actual === entry.sha256 ? null : `${entry.name}: sha256 ${actual} != pinned ${entry.sha256}`;
}

function download(url, target) {
  if (!/^https:\/\/(github\.com\/pyodide\/pyodide\/releases\/download\/|files\.pythonhosted\.org\/packages\/)/.test(url)) {
    fail(`refusing to download from an unpinned source: ${url}`);
  }
  fs.mkdirSync(path.dirname(target), { recursive: true });
  const partial = `${target}.part`;
  console.log(`pyodide: downloading ${url}`);
  try {
    execFileSync("curl", ["-fsSL", "--retry", "4", "--retry-delay", "2", "-o", partial, url], { stdio: "inherit" });
  } catch (e) {
    fail(`download failed (${url}): ${e.message}`);
  }
  fs.renameSync(partial, target);
}

function fetchAll() {
  const entries = expected();
  const missing = entries.filter((e) => verify(path.join(OUT, e.name), e) !== null);
  if (missing.length === 0) {
    clean(entries);
    console.log(`pyodide: ${entries.length} files verified in ${path.relative(ROOT, OUT)}`);
    return;
  }
  fs.mkdirSync(OUT, { recursive: true });
  const fromArchive = missing.filter((e) => e.from === "archive");
  if (fromArchive.length > 0) {
    const archive = path.join(CACHE, path.basename(LOCK.archive.url));
    if (!fs.existsSync(archive) || sha256(archive) !== LOCK.archive.sha256) download(LOCK.archive.url, archive);
    if (sha256(archive) !== LOCK.archive.sha256) fail("archive checksum does not match the pinned value");
    const tmp = fs.mkdtempSync(path.join(CACHE, "extract-"));
    try {
      execFileSync("tar", ["-xjf", archive, "-C", tmp, ...fromArchive.map((e) => `pyodide/${e.name}`)], { stdio: "inherit" });
      for (const e of fromArchive) {
        const src = path.join(tmp, "pyodide", e.name);
        const problem = verify(src, e);
        if (problem) fail(problem);
        fs.copyFileSync(src, path.join(OUT, e.name));
      }
    } finally {
      fs.rmSync(tmp, { recursive: true, force: true });
    }
  }
  for (const e of missing.filter((x) => x.from !== "archive")) {
    const cached = path.join(CACHE, "wheels", e.name);
    if (verify(cached, e) !== null) download(e.from, cached);
    const problem = verify(cached, e);
    if (problem) fail(problem);
    fs.copyFileSync(cached, path.join(OUT, e.name));
  }
  clean(entries);
  const problems = entries.map((e) => verify(path.join(OUT, e.name), e)).filter(Boolean);
  if (problems.length) fail(problems.join("; "));
  console.log(`pyodide: ${entries.length} files placed and verified in ${path.relative(ROOT, OUT)}`);
}

/** Only pinned files: anything else in the output directory is removed. */
function clean(entries) {
  const names = new Set(entries.map((e) => e.name));
  for (const f of fs.readdirSync(OUT)) if (!names.has(f)) fs.rmSync(path.join(OUT, f), { recursive: true, force: true });
}

function check() {
  const problems = [];
  const entries = expected();
  for (const dir of [OUT, path.join(ROOT, "dist", "pyodide", LOCK.version)]) {
    if (dir !== OUT && !fs.existsSync(dir)) continue;
    for (const e of entries) {
      const problem = verify(path.join(dir, e.name), e);
      if (problem) problems.push(`${path.relative(ROOT, dir)}: ${problem}`);
    }
    if (fs.existsSync(dir)) {
      const names = new Set(entries.map((e) => e.name));
      for (const f of fs.readdirSync(dir)) if (!names.has(f)) problems.push(`${path.relative(ROOT, dir)}: unpinned file ${f}`);
    }
  }
  for (const p of Object.values(LOCK.packages)) {
    if (p.file_name.includes("/") || p.file_name.includes(":")) problems.push(`${p.file_name}: file names must be plain`);
    if (p.source !== "release" && !p.source.startsWith("https://files.pythonhosted.org/")) problems.push(`${p.file_name}: unexpected source`);
  }
  if (Object.keys(LOCK.packages).includes("micropip")) problems.push("micropip must not be bundled");
  // The sandbox may only name the unresolvable sentinel; any other absolute URL would be a network path.
  for (const f of fs.readdirSync(SANDBOX_SRC)) {
    const text = fs.readFileSync(path.join(SANDBOX_SRC, f), "utf8");
    for (const m of text.matchAll(/\b(?:https?|wss?|ftp):\/\/[^\s"'`)]*/g)) {
      if (!m[0].startsWith(SENTINEL)) problems.push(`src/code-sandbox/${f}: external URL ${m[0]}`);
    }
    if (/cdn\.jsdelivr|import\s+micropip|loadPackage\(\s*["']micropip|pyfetch\(/.test(text.replace(/\/\/.*$/gm, ""))) {
      problems.push(`src/code-sandbox/${f}: references a CDN or package installer`);
    }
  }
  if (problems.length) fail(`check failed:\n  ${problems.join("\n  ")}`);
  console.log(`pyodide: check ok (${entries.length} pinned files, ${(LOCK.totalBytes / 1e6).toFixed(1)} MB, no external URLs)`);
}

if (process.argv.includes("--check")) check();
else fetchAll();

// TU-07e1: builds the browser test page for code_sandbox_e2e.cjs with the app's own pinned Pyodide bundle.
import { defineConfig } from "vite";
import path from "node:path";

export default defineConfig({
  root: path.resolve(import.meta.dirname),
  publicDir: path.resolve(import.meta.dirname, "../../public"),
  logLevel: "warn",
  build: {
    outDir: process.env.CODE_SANDBOX_OUT || path.resolve(import.meta.dirname, "../../node_modules/.code-sandbox-e2e"),
    emptyOutDir: true,
    target: "es2021",
    copyPublicDir: false,
  },
});

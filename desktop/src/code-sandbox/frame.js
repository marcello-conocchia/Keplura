// TU-07e1: bootstrap of the sandboxed frame (sandbox="allow-scripts", opaque origin, CSP from the srcdoc).
// It only starts the worker and relays messages between the app and the worker; it holds no data itself.
(() => {
  const app = window.parent;
  let worker = null;
  window.addEventListener("message", (event) => {
    if (event.source !== app) return;
    const m = event.data;
    if (!m || typeof m !== "object") return;
    if (m.type === "start" && worker === null && typeof m.source === "string") {
      const url = URL.createObjectURL(new Blob([m.source], { type: "text/javascript" }));
      worker = new Worker(url);
      worker.onmessage = (w) => app.postMessage(w.data, "*");
      worker.onerror = (e) => {
        e.preventDefault();
        app.postMessage({ type: "crashed", message: String(e.message || "Worker-Fehler") }, "*");
      };
      return;
    }
    if (worker !== null) worker.postMessage(m, m.type === "asset-data" && m.data ? [m.data] : []);
  });
  app.postMessage({ type: "frame-ready" }, "*");
})();

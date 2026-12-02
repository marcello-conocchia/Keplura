// TU-07e1 browser test page: the REAL sandbox module (src/code-sandbox/sandbox.ts with its frame and worker),
// built by vite exactly like the app. The harness drives it through window.sandboxTest.
import { CodeSandbox, sandboxFor, type SandboxHardening } from "../../src/code-sandbox/sandbox";

const boxes = new Map<string, CodeSandbox>();

declare global { interface Window { sandboxTest: unknown } }

window.sandboxTest = {
  async run(key: string, code: string, timeoutMs = 30000, hardening?: SandboxHardening, files: { name: string; text: string }[] = []) {
    let box = boxes.get(key);
    if (!box) {
      box = hardening ? new CodeSandbox(hardening) : new CodeSandbox();
      boxes.set(key, box);
    }
    return box.run(code, files, timeoutMs);
  },
  /** Same manager the chat view uses: one sandbox per open chat. */
  async chat(conversationId: number, code: string) {
    return sandboxFor(conversationId).run(code, [], 30000);
  },
  dispose(key: string) {
    boxes.get(key)?.dispose();
    boxes.delete(key);
  },
  frames() { return document.querySelectorAll("iframe").length; },
};
document.body.dataset.ready = "1";

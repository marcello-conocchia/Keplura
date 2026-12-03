// TU-07e1 browser test page: the REAL sandbox module (src/code-sandbox/sandbox.ts with its frame and worker),
// built by vite exactly like the app. The harness drives it through window.sandboxTest.
import { CodeSandbox, leaseSandbox, releaseSandbox, sandboxFor, type SandboxHardening } from "../../src/code-sandbox/sandbox";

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
  /** dispose() while start() still prepares the frame document: no frame may be attached afterwards. */
  async disposeWhileStarting() {
    const before = document.querySelectorAll("iframe").length;
    const box = new CodeSandbox();
    const pending = box.run("print(1)", [], 30000);
    box.dispose();
    const r = await pending;
    await new Promise((resolve) => setTimeout(resolve, 1000));
    return { error: r.error, framesAdded: document.querySelectorAll("iframe").length - before };
  },
  /**
   * The order of runCodeJob: lease, await (attachments), then take the sandbox. A release during the await
   * (logout, chat view left) must leave no sandbox; a lease taken after it works again.
   */
  async releaseDuringAttachments(conversationId: number) {
    const lease = leaseSandbox(conversationId);
    await new Promise((resolve) => setTimeout(resolve, 50));
    releaseSandbox();
    const framesAfterRelease = document.querySelectorAll("iframe").length;
    // What runCodeJob does next: take the sandbox and, if there is one, run the code in it.
    const late = lease.sandbox();
    if (late) await late.run("print('late')", [], 60000);
    const framesAfterJob = document.querySelectorAll("iframe").length;
    const fresh = leaseSandbox(conversationId).sandbox();
    const r = fresh ? await fresh.run("print('fresh')", [], 60000) : null;
    releaseSandbox(conversationId);
    return { lateSandbox: late !== null, framesAfterRelease, framesAfterJob, fresh: r ? r.stdout.trim() : null };
  },
};
document.body.dataset.ready = "1";

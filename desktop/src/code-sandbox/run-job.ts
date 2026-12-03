// TU-07e1: executes one code job from the answer stream and posts the result back to the server.
import type { CodeJob } from "../api";
import { chatAttachmentText, getChatContext, submitCodeExecution, type CodeExecutionResult } from "../productivity-api";
import { leaseSandbox, type SandboxFile } from "./sandbox";

/** Leaves time for the upload before the server's own deadline ends the call. */
const UPLOAD_MARGIN_MS = 1500;
const MAX_ATTACHMENTS = 20;

/** Attachments of this chat as text files, read in parallel through the normal (rights-checked) API. */
async function attachments(orgId: number, job: CodeJob): Promise<SandboxFile[]> {
  const context = await getChatContext(orgId, job.conversationId);
  if (context.kind !== "ok") return [];
  const texts = await Promise.all(context.value.attachments.slice(0, MAX_ATTACHMENTS).map(async (a) => {
    const text = await chatAttachmentText(orgId, job.conversationId, a.id).catch(() => null);
    return text === null ? null : { name: a.filename.endsWith(".txt") ? a.filename : `${a.filename}.txt`, text };
  }));
  return texts.filter((f): f is SandboxFile => f !== null);
}

/**
 * Runs the job in the chat's sandbox and posts the result. Never throws. {@link receivedAt}: when the job
 * arrived from the stream; the run's limit counts from there so the result fits inside the server's deadline.
 * If the sandbox was released while the attachments loaded (chat switched, view left, session ended), nothing
 * runs and nothing is posted: the server's deadline or cancellation ends the call as for any unanswered job.
 */
export async function runCodeJob(orgId: number, job: CodeJob, receivedAt: number = Date.now()): Promise<"posted" | "rejected"> {
  const lease = leaseSandbox(job.conversationId);
  let files: SandboxFile[] = [];
  try {
    files = await attachments(orgId, job);
  } catch {
    files = [];
  }
  const sandbox = lease.sandbox();
  if (!sandbox) return "rejected";
  const budget = Math.max(1000, job.timeoutMs - UPLOAD_MARGIN_MS - (Date.now() - receivedAt));
  const r = await sandbox.run(job.code, files, budget);
  const result: CodeExecutionResult = {
    executionId: job.executionId,
    stdout: r.stdout,
    stderr: r.stderr,
    result: r.result,
    error: r.error,
    images: r.images,
  };
  const posted = await submitCodeExecution(orgId, job.conversationId, job.callId, result);
  return posted.kind === "ok" ? "posted" : "rejected";
}

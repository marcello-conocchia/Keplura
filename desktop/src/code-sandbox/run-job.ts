// TU-07e1: executes one code job from the answer stream and posts the result back to the server.
import type { CodeJob } from "../api";
import { chatAttachmentText, getChatContext, submitCodeExecution, type CodeExecutionResult } from "../productivity-api";
import { sandboxFor, type SandboxFile } from "./sandbox";

/** Leaves time for the upload before the server's own deadline ends the call. */
const UPLOAD_MARGIN_MS = 1500;
const MAX_ATTACHMENTS = 20;

/** Attachments of this chat as text files, read through the normal (rights-checked) API. */
async function attachments(orgId: number, job: CodeJob): Promise<SandboxFile[]> {
  const context = await getChatContext(orgId, job.conversationId);
  if (context.kind !== "ok") return [];
  const files: SandboxFile[] = [];
  for (const a of context.value.attachments.slice(0, MAX_ATTACHMENTS)) {
    const text = await chatAttachmentText(orgId, job.conversationId, a.id);
    if (text !== null) files.push({ name: a.filename.endsWith(".txt") ? a.filename : `${a.filename}.txt`, text });
  }
  return files;
}

/** Runs the job in the chat's sandbox and posts the result. Never throws. */
export async function runCodeJob(orgId: number, job: CodeJob): Promise<"posted" | "rejected"> {
  const started = Date.now();
  let files: SandboxFile[] = [];
  try {
    files = await attachments(orgId, job);
  } catch {
    files = [];
  }
  const budget = Math.max(1000, job.timeoutMs - UPLOAD_MARGIN_MS - (Date.now() - started));
  const r = await sandboxFor(job.conversationId).run(job.code, files, budget);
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

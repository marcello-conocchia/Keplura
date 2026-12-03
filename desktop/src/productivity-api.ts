// Chat-Produktivität: Vorlagen, globale Suche, Anhänge (PO-Freigabe 14.11.2026).
import { desktopFetch, inTauri } from "./transport";
import { serverUrl } from "./api";
import { tr, serverText, translateServer } from "./i18n";

export type Res<T> = { kind: "ok"; value: T } | { kind: "error"; message: string } | { kind: "expired" };

export async function call<T>(method: string, path: string, body?: unknown, timeoutMs = 30000): Promise<Res<T>> {
  let r: Response;
  try {
    r = await desktopFetch(`${serverUrl}${path}`, {
      method,
      headers: body === undefined || body instanceof FormData ? undefined : { "Content-Type": "application/json" },
      body: body === undefined ? undefined : body instanceof FormData ? body : JSON.stringify(body),
      signal: AbortSignal.timeout(timeoutMs),
    });
  } catch {
    return { kind: "error", message: tr("Der Server hat nicht geantwortet. Bitte versuche es erneut.") };
  }
  if (r.status === 401) return { kind: "expired" };
  if (!r.ok) {
    let message = r.status === 403 ? tr("Dafür fehlt dir die Berechtigung.")
      : r.status === 404 ? tr("Der Eintrag existiert nicht mehr.")
      : r.status === 413 ? tr("Die Datei ist zu groß.")
      : tr("Das hat nicht geklappt. Bitte versuche es erneut.");
    try {
      const e = (await r.json()) as { error?: string };
      if (e.error && r.status === 400) message = serverText(e.error);
    } catch {
      /* kein Inhalt */
    }
    return { kind: "error", message };
  }
  if (r.status === 204) return { kind: "ok", value: undefined as T };
  try {
    return { kind: "ok", value: translateServer((await r.json()) as T) };
  } catch {
    return { kind: "ok", value: undefined as T };
  }
}

export interface PromptTemplate { id: number; spaceId: number | null; title: string; body: string; canEdit: boolean }

export const listTemplates = (orgId: number, spaceId: number | null) =>
  call<PromptTemplate[]>("GET", `/api/v1/orgs/${orgId}/templates${spaceId ? `?spaceId=${spaceId}` : ""}`);
export const createTemplate = (orgId: number, spaceId: number | null, title: string, body: string) =>
  call<PromptTemplate>("POST", `/api/v1/orgs/${orgId}/templates`, { spaceId, title, body });
export const deleteTemplate = (orgId: number, id: number) => call<void>("DELETE", `/api/v1/orgs/${orgId}/templates/${id}`);

export interface GlobalSearchResult {
  spaces: { id: number; name: string }[];
  knowledgeBases: { id: number; spaceId: number; name: string; spaceName: string }[];
  documents: { id: number; kbId: number; spaceId: number; filename: string; kbName: string }[];
  conversations: { id: number; spaceId: number; title: string; knowledgeBaseId: number | null }[];
}
export const globalSearch = (orgId: number, q: string) =>
  call<GlobalSearchResult>("GET", `/api/v1/orgs/${orgId}/search/global?q=${encodeURIComponent(q)}`, undefined, 10000);

export interface ChatAttachment { id: number; filename: string; charCount: number; truncated: boolean; createdAt: string }
export interface ChatContext { knowledgeBaseId: number | null; extraKnowledgeBaseIds: number[]; attachments: ChatAttachment[] }
const convPath = (orgId: number, cid: number) => `/api/v1/orgs/${orgId}/chat/conversations/${cid}`;
export const getChatContext = (orgId: number, cid: number) => call<ChatContext>("GET", `${convPath(orgId, cid)}/context`);
export interface ChatToolSelection {
  selectedIds: string[] | null;
  tools: { id: string; name: string; source: string; risk: "READ" | "WRITE" | "CRITICAL" }[];
  /** TU-05b: tools the current chat model offers by default (null = every approved tool). */
  modelDefaultIds: string[] | null;
  /** TU-05b: the current chat model never gets tools. */
  modelToolsOff: boolean;
  /** TU-06b: servers whose approved tools need the person's own connection first. */
  connectionsRequired: { kind: ConnectionKind; serverId: number; name: string }[];
}
export const getChatToolSelection = (orgId: number, cid: number) =>
  call<ChatToolSelection>("GET", `${convPath(orgId, cid)}/tool-selection`);
export const setChatToolSelection = (orgId: number, cid: number, selectedIds: string[] | null) =>
  call<ChatToolSelection>("PUT", `${convPath(orgId, cid)}/tool-selection`, { selectedIds });
export const setChatKnowledgeBases = (orgId: number, cid: number, knowledgeBaseIds: number[]) =>
  call<ChatContext>("PUT", `${convPath(orgId, cid)}/knowledge-bases`, { knowledgeBaseIds });
export function uploadChatAttachment(orgId: number, cid: number, file: File) {
  const fd = new FormData();
  fd.append("file", file);
  return call<ChatAttachment>("POST", `${convPath(orgId, cid)}/attachments`, fd, 120000);
}
export const deleteChatAttachment = (orgId: number, cid: number, id: number) =>
  call<void>("DELETE", `${convPath(orgId, cid)}/attachments/${id}`);

/** TU-07e1: extracted text of one attachment of this chat (rights checked by the server), for /mnt/uploads/. */
export async function chatAttachmentText(orgId: number, cid: number, id: number): Promise<string | null> {
  try {
    const r = await desktopFetch(`${serverUrl}${convPath(orgId, cid)}/attachments/${id}/text`, { signal: AbortSignal.timeout(15000) });
    return r.ok ? await r.text() : null;
  } catch {
    return null;
  }
}

/** TU-07e1: the result of one code job, posted back by this app (session + CSRF). */
export interface CodeExecutionResult {
  executionId: string;
  stdout: string;
  stderr: string;
  result: string;
  error: string;
  images: { mediaType: "image/png" | "image/jpeg"; data: string }[];
}
export const submitCodeExecution = (orgId: number, cid: number, callId: string, result: CodeExecutionResult) =>
  call<void>("POST", `${convPath(orgId, cid)}/tool-calls/${encodeURIComponent(callId)}/execution`, result, 60000);

export const webSearchStatus = (orgId: number) =>
  call<{ enabled: boolean; provider: string }>("GET", `/api/v1/orgs/${orgId}/web-search/status`);

export interface WebSearchAdmin {
  source: "admin" | "env"; provider: "none" | "searxng" | "brave" | "tavily"; url: string; hasApiKey: boolean;
  results: number; blockedDomains: string; enabled: boolean; secretStorageAvailable: boolean;
}
export const getWebSearchAdmin = () => call<WebSearchAdmin>("GET", "/api/v1/admin/web-search");
export const putWebSearchAdmin = (input: { provider: string; url: string; apiKey: string | null; results: number; blockedDomains: string }) =>
  call<WebSearchAdmin>("PUT", "/api/v1/admin/web-search", input);
export const testWebSearchAdmin = () =>
  call<{ ok: boolean; message: string; results: { title: string; url: string; snippet: string }[] }>("POST", "/api/v1/admin/web-search/test", undefined, 30000);

/** TU-01: risk class is set by an admin only; unclassified tools stay blocked. */
export type ToolRisk = "READ" | "WRITE" | "CRITICAL";
export interface McpTool {
  name: string; description: string;
  /** effectively approved (classified, schema supported, ticked); CRITICAL still needs a per-call confirmation */
  enabled: boolean;
  risk: ToolRisk | null; schemaSupported: boolean; schemaProblem: string | null;
  /** approval from before TU-01 without a risk class — no longer effective */
  legacyApproval: boolean;
}
export interface McpServer {
  id: number; name: string; url: string; hasToken: boolean; enabled: boolean;
  tools: McpTool[]; lastCheckedAt: string | null; lastError: string | null;
  allSpaces: boolean; spaceIds: number[];
}
const MCP = "/api/v1/admin/mcp-servers";
export const listMcpServers = () => call<McpServer[]>("GET", MCP);
export interface OrgToolSettings { knowledgeEnabled: boolean; webSearchEnabled: boolean; chatToolsEnabled: boolean; memoryEnabled: boolean; codeInterpreterEnabled: boolean; webSearchAvailable: boolean; servers: {serverId: number; name: string; internal: boolean; kind: "mcp" | "openapi"}[] }
export const getOrgToolSettings = (orgId: number) => call<OrgToolSettings>("GET", `/api/v1/orgs/${orgId}/tools/settings`);
export const updateOrgToolSettings = (orgId: number,input: {knowledgeEnabled?: boolean; webSearchEnabled?: boolean; chatToolsEnabled?: boolean; memoryEnabled?: boolean; codeInterpreterEnabled?: boolean; serverId?: number; internal?: boolean; kind?: "mcp" | "openapi"}) =>
  call<OrgToolSettings>("PUT", `/api/v1/orgs/${orgId}/tools/settings`, input);
export const createMcpServer = (input: { name: string; url: string; token: string | null; bridge?: boolean }) => call<McpServer>("POST", MCP, input, 60000);
export const updateMcpServer = (id: number, input: { name?: string; url?: string; token?: string | null; bridge?: boolean; enabled?: boolean; enabledTools?: string[]; allSpaces?: boolean; spaceIds?: number[]; toolRisks?: Record<string, ToolRisk | ""> }) =>
  call<McpServer>("PATCH", `${MCP}/${id}`, input);
export const refreshMcpServer = (id: number) => call<McpServer>("POST", `${MCP}/${id}/refresh`, undefined, 60000);
export const deleteMcpServer = (id: number) => call<void>("DELETE", `${MCP}/${id}`);
export const listMcpSpaces = () => call<{ id: number; name: string; orgName: string }[]>("GET", `${MCP}/spaces`);
/** TU-06a: OpenAPI tool servers; operations are tools only after an admin class and approval. */
export interface OpenApiTool {
  name: string | null; method: string; path: string; description: string;
  enabled: boolean; risk: ToolRisk | null; usable: boolean; problem: string | null;
}
export type OpenApiAuthMode = "none" | "bearer" | "oauth";
export interface OpenApiServer {
  id: number; name: string; specUrl: string; baseUrl: string; authMode: OpenApiAuthMode; hasToken: boolean; enabled: boolean;
  tools: OpenApiTool[]; lastCheckedAt: string | null; lastError: string | null; allSpaces: boolean; spaceIds: number[];
}
export interface OpenApiInput {
  name?: string; specUrl?: string; baseUrl?: string; authMode?: OpenApiAuthMode; token?: string | null; enabled?: boolean;
  enabledTools?: string[]; allSpaces?: boolean; spaceIds?: number[]; toolRisks?: Record<string, ToolRisk | "">;
}
const OPENAPI = "/api/v1/admin/openapi-servers";
export const listOpenApiServers = () => call<OpenApiServer[]>("GET", OPENAPI);
export const createOpenApiServer = (input: OpenApiInput) => call<OpenApiServer>("POST", OPENAPI, input, 60000);
export const updateOpenApiServer = (id: number, input: OpenApiInput) => call<OpenApiServer>("PATCH", `${OPENAPI}/${id}`, input);
export const refreshOpenApiServer = (id: number) => call<OpenApiServer>("POST", `${OPENAPI}/${id}/refresh`, undefined, 60000);
export const deleteOpenApiServer = (id: number) => call<void>("DELETE", `${OPENAPI}/${id}`);
/** TU-06b: personal OAuth connections. Tokens never reach the desktop; only connected yes/no. */
export type ConnectionKind = "mcp" | "openapi";
export interface PersonalConnection { kind: ConnectionKind; serverId: number; name: string; connected: boolean; connectedSince: string | null }
export type ConnectionFlowStatus = "PENDING" | "CONNECTED" | "FAILED" | "EXPIRED";
export const listConnections = (orgId: number) => call<PersonalConnection[]>("GET", `/api/v1/orgs/${orgId}/connections`);
export const startConnection = (orgId: number, kind: ConnectionKind, serverId: number) =>
  call<{ flowId: string; authorizationUrl: string }>("POST", `/api/v1/orgs/${orgId}/connections/${kind}/${serverId}/start?desktop=${inTauri()}`);
export const connectionStatus = (orgId: number, flowId: string) =>
  call<{ status: ConnectionFlowStatus }>("GET", `/api/v1/orgs/${orgId}/connections/flows/${encodeURIComponent(flowId)}`);
export const completeConnection = (orgId: number, handoff: string) =>
  call<{ status: ConnectionFlowStatus; kind: ConnectionKind; serverId: number }>("POST", `/api/v1/orgs/${orgId}/connections/complete`, { handoff });
export const disconnectConnection = (orgId: number, kind: ConnectionKind, serverId: number) =>
  call<void>("DELETE", `/api/v1/orgs/${orgId}/connections/${kind}/${serverId}`);
export interface OAuthClientView {
  kind: ConnectionKind; serverId: number; serverName: string; configured: boolean; authorizeUrl: string | null; tokenUrl: string | null;
  revokeUrl: string | null; clientId: string | null; hasClientSecret: boolean; scopes: string | null; connectedCount: number;
}
export interface OAuthClientInput { authorizeUrl: string; tokenUrl: string; revokeUrl: string | null; clientId: string; clientSecret: string | null; scopes: string | null }
export const listOAuthClients = () => call<OAuthClientView[]>("GET", "/api/v1/admin/oauth-clients");
export const putOAuthClient = (kind: ConnectionKind, serverId: number, input: OAuthClientInput) =>
  call<OAuthClientView>("PUT", `/api/v1/admin/oauth-clients/${kind}/${serverId}`, input);
export const deleteOAuthClient = (kind: ConnectionKind, serverId: number) => call<void>("DELETE", `/api/v1/admin/oauth-clients/${kind}/${serverId}`);
/** TU-06d: bytes of one verified tool artifact; null on any refusal (404 for everyone but the owner). */
export async function fetchToolArtifact(orgId: number, cid: number, artifactId: string): Promise<Blob | null> {
  try {
    const r = await desktopFetch(`${serverUrl}${convPath(orgId, cid)}/tool-artifacts/${encodeURIComponent(artifactId)}`,
      { signal: AbortSignal.timeout(30000) });
    return r.ok ? await r.blob() : null;
  } catch {
    return null;
  }
}
export const listMcpCalls = () => call<{ called_at: string; server_name: string; tool_name: string; duration_ms: number; ok: boolean; error: string | null; user_id: number; risk: ToolRisk | null }[]>("GET", `${MCP}/calls`);

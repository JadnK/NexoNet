/** Thin wrapper around fetch for the NexoNet API. Errors carry the server's message. */

export class ApiError extends Error {
  constructor(message: string, public status: number, public data: Record<string, unknown> = {}) {
    super(message);
  }
}

async function request<T>(method: string, path: string, body?: unknown, raw = false): Promise<T> {
  const headers: Record<string, string> = { "X-Requested-With": "nexonet" };
  let payload: BodyInit | undefined;
  if (body instanceof FormData) {
    payload = body;
  } else if (typeof body === "string" && raw) {
    payload = body;
    headers["Content-Type"] = "text/plain; charset=utf-8";
  } else if (body !== undefined) {
    payload = JSON.stringify(body);
    headers["Content-Type"] = "application/json";
  }
  const response = await fetch(path, { method, headers, body: payload, credentials: "same-origin" });
  const text = await response.text();
  let data: unknown = undefined;
  if (text) {
    try {
      data = JSON.parse(text);
    } catch {
      data = text;
    }
  }
  if (!response.ok) {
    const obj = (data && typeof data === "object" ? data : {}) as Record<string, unknown>;
    const message = (obj.error as string) || (typeof data === "string" && data) || `Fehler ${response.status}`;
    if (response.status === 401 && !path.startsWith("/api/auth/")) {
      window.dispatchEvent(new CustomEvent("nexonet:unauthorized"));
    }
    throw new ApiError(message, response.status, obj);
  }
  return data as T;
}

export const api = {
  get: <T>(path: string) => request<T>("GET", path),
  post: <T>(path: string, body?: unknown) => request<T>("POST", path, body ?? {}),
  put: <T>(path: string, body?: unknown) => request<T>("PUT", path, body ?? {}),
  putText: <T>(path: string, text: string) => request<T>("PUT", path, text, true),
  del: <T>(path: string) => request<T>("DELETE", path),
  /** `paths`: relative path per file (folder uploads), in the same order as `files`. */
  upload: <T>(path: string, files: File[] | FileList, field = "files", paths?: string[]) => {
    const form = new FormData();
    Array.from(files).forEach((file, i) => {
      form.append(field, file);
      if (paths) form.append("paths", paths[i]);
    });
    return request<T>("POST", path, form);
  },
};

export const enc = encodeURIComponent;

/** One LuckPerms node: "essentials.fly", "group.vip", "prefix.100.&6[VIP] ", ... */
export interface RankNode {
  key: string;
  value: boolean;
  contexts: Record<string, string>;
  /** Unix seconds, null = permanent. */
  expiry?: number | null;
}

export interface RankGroup {
  name: string;
  nodes: RankNode[];
  updatedAt: number;
}

export interface RankMember {
  uuid: string;
  name: string | null;
  nodes: RankNode[];
  updatedAt: number;
}

export interface RankPending {
  id: number;
  kind: "group" | "user";
  target: string;
  label: string;
  nodes: RankNode[];
  deleted: boolean;
  service: string;
  createdAt: number;
  /** Existed on the server before NexoNet managed it (e.g. an existing LuckPerms database). */
  imported: boolean;
}

export interface RanksOverview {
  groups: RankGroup[];
  users: RankMember[];
  pending: RankPending[];
  autoAccept: boolean;
  servers: { name: string; task: string; proxy: boolean; luckperms: string | null }[];
  tasks: { name: string; proxy: boolean }[];
}

export interface UpdateInfo {
  current: string;
  latest: string | null;
  notes: string | null;
  url: string | null;
  publishedAt: string | null;
  available: boolean;
  checkedAt: number | null;
  error: string | null;
  state: "IDLE" | "DOWNLOADING" | "RESTARTING" | "FAILED";
  message: string | null;
  progress: number;
  /** Why this installation cannot update itself (Docker, dev build, no write access). */
  blocker: string | null;
  autoCheck: boolean;
}

export type ServiceState = "PREPARING" | "STARTING" | "RUNNING" | "STOPPING" | "STOPPED" | "CRASHED";

export interface PlayerInfo { uuid: string; name: string; server?: string | null }

export interface Service {
  name: string; task: string; node: string; environment: string; state: ServiceState;
  host?: string; port: number; pid: number; memoryMb: number; staticService: boolean; standalone: boolean;
  version: string; build?: string; onlinePlayers: number; maxPlayers: number; players: PlayerInfo[];
  tps?: number | null; mspt?: number | null; heapUsed: number; heapMax: number; cpu: number; rss: number;
  bridgeConnected: boolean; bridgeOutdated?: boolean; bridgeVersion?: string | null; createdAt: number; startedAt: number; message?: string | null; exitCode?: number | null;
}

export interface Task {
  name: string; environment: string; version: string; build: string; customJar: string;
  memoryMb: number; minOnline: number; maxOnline: number; maxPlayers: number; startPort: number;
  staticServices: boolean; standalone: boolean; enabled: boolean; maintenance: boolean; whitelist: boolean;
  fallback: boolean; fallbackPriority: number; templates: string[]; jvmPreset: string;
  jvmFlags: string[]; processArgs: string[]; javaRuntime: string; nodes: string[];
  environmentVariables: Record<string, string>; startOrder: number;
  autoScale: { enabled: boolean; playerThreshold: number; idleStopSeconds: number };
  servicesTotal?: number; servicesRunning?: number; onlinePlayers?: number; status?: string | null;
}

export interface EnvironmentInfo { id: string; name: string; proxy: boolean; bridge: boolean; software: string }
export interface TemplateInfo { name: string; size: number; files: number; plugins: number; modified: number; usedBy: string[] }
export interface FileEntry { name: string; path: string; directory: boolean; size: number; modified: number }
export interface PluginInfo {
  file: string; name: string; version: string; platform: string; description: string;
  authors: string[]; enabled: boolean; size: number; managed: boolean;
}

export interface NodeStats {
  name: string; connected: boolean; version?: string; os?: string; arch?: string; cores: number; cpuLoad: number;
  memoryTotal: number; memoryAvailable: number; reservedMb: number; maxMemoryMb: number; services: number;
  maxServices: number; uptimeMs: number; address?: string; javaVersions: number[];
}
export interface NodeView { name: string; local: boolean; connected: boolean; stats: NodeStats; lastSeenAt?: number | null; createdAt?: number | null }

export interface Role { id: number; name: string; description: string; color: string; permissions: string[]; system: boolean; createdAt: number }
export interface User { id: number; username: string; totpEnabled: boolean; disabled: boolean; createdAt: number; lastLoginAt?: number | null; roles: Role[] }
export interface PermissionDef { key: string; scope: "GLOBAL" | "TASK" | "TEMPLATE"; group: string; description: string }

export interface Me {
  id: number; username: string; totpEnabled: boolean; roles: { id: number; name: string; color: string }[];
  grants: string[]; admin: boolean; capabilities: Record<string, "all" | "some" | "none">; require2fa: boolean;
}

export interface Job {
  id: string; title: string; owner: string; createdAt: number; state: "RUNNING" | "DONE" | "FAILED";
  progress: number; message: string; finishedAt?: number | null; log: string[];
}

export interface AuditEntry {
  id: number; ts: number; userId?: number | null; username: string; ip?: string | null;
  action: string; target?: string | null; details?: string | null;
}

export interface Overview {
  network: string; version: string; uptimeMs: number; onlinePlayers: number; maxPlayers: number; proxyType: string;
  services: { total: number; running: number; starting: number; stopping: number };
  tasks: number; nodes: { total: number; connected: number; reservedMb: number; maxMb: number };
  autoScalerPaused: boolean; warnings: { id: string; text: string; level?: string }[];
}

export interface VersionInfo { id: string; stable: boolean; javaMin?: number | null }
export interface BuildInfo { id: string; time: number; channel: string }
export interface CachedSoftware {
  type: string; version: string; build: string; fileName: string; size: number; sha256: string;
  javaMin?: number | null; downloadedAt: number;
}
export interface JavaRuntime { id: string; path: string; feature: number; version: string; vendor: string; managed: boolean }

export interface Project {
  source: string; id: string; slug: string; name: string; summary: string; author: string; downloads: number;
  iconUrl?: string | null; url: string; platforms: string[]; gameVersions: string[]; downloadable: boolean;
  note?: string | null; updated: number;
}
export interface ProjectVersion {
  id: string; name: string; version: string; gameVersions: string[]; platforms: string[]; fileName: string;
  downloadUrl: string; size: number; published: number; channel: string;
}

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

/** Upload with progress events – fetch cannot report upload progress, XMLHttpRequest can. */
function uploadRequest<T>(path: string, form: FormData, onProgress?: (loaded: number, total: number) => void): Promise<T> {
  return new Promise<T>((resolve, reject) => {
    const xhr = new XMLHttpRequest();
    xhr.open("POST", path);
    xhr.withCredentials = true;
    xhr.setRequestHeader("X-Requested-With", "nexonet");
    if (onProgress) {
      xhr.upload.onprogress = (e) => onProgress(e.loaded, e.lengthComputable ? e.total : 0);
    }
    xhr.onerror = () => reject(new ApiError("Verbindung zum Panel unterbrochen", 0));
    xhr.onabort = () => reject(new ApiError("Upload abgebrochen", 0));
    xhr.onload = () => {
      let data: unknown = undefined;
      if (xhr.responseText) {
        try {
          data = JSON.parse(xhr.responseText);
        } catch {
          data = xhr.responseText;
        }
      }
      if (xhr.status >= 200 && xhr.status < 300) {
        resolve(data as T);
        return;
      }
      const obj = (data && typeof data === "object" ? data : {}) as Record<string, unknown>;
      const message = (obj.error as string) || (typeof data === "string" && data) || `Fehler ${xhr.status}`;
      if (xhr.status === 401) window.dispatchEvent(new CustomEvent("nexonet:unauthorized"));
      reject(new ApiError(message, xhr.status, obj));
    };
    xhr.send(form);
  });
}

export const api = {
  get: <T>(path: string) => request<T>("GET", path),
  post: <T>(path: string, body?: unknown) => request<T>("POST", path, body ?? {}),
  put: <T>(path: string, body?: unknown) => request<T>("PUT", path, body ?? {}),
  putText: <T>(path: string, text: string) => request<T>("PUT", path, text, true),
  del: <T>(path: string) => request<T>("DELETE", path),
  /** `paths`: relative path per file (folder uploads), in the same order as `files`. */
  upload: <T>(
    path: string,
    files: File[] | FileList,
    field = "files",
    paths?: string[],
    onProgress?: (loaded: number, total: number) => void,
  ) => {
    const form = new FormData();
    Array.from(files).forEach((file, i) => {
      form.append(field, file);
      if (paths) form.append("paths", paths[i]);
    });
    return uploadRequest<T>(path, form, onProgress);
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

/** A network-wide ban or mute. Times in milliseconds. */
export interface Punishment {
  id: number;
  kind: "ban" | "mute";
  uuid: string;
  name: string;
  reason: string;
  createdAt: number;
  expiresAt?: number | null;
  createdBy: string;
  revokedAt?: number | null;
  revokedBy?: string | null;
}

export interface RanksOverview {
  groups: RankGroup[];
  users: RankMember[];
  pending: RankPending[];
  autoAccept: boolean;
  /** NexoNet points every LuckPerms at the network database before a server starts. */
  luckpermsNetworkDb: boolean;
  /** A network database is set up. */
  networkDb: boolean;
  servers: { name: string; task: string; proxy: boolean; luckperms: string | null }[];
  tasks: { name: string; proxy: boolean }[];
}

export interface RankImportEntry {
  name: string;
  source: string;
  action: "create" | "update" | "unchanged" | "error";
  nodes: number;
  added: number;
  removed: number;
  warnings: string[];
  error: string | null;
}

export interface RankImportResult {
  dryRun: boolean;
  mode: "merge" | "replace";
  ranks: RankImportEntry[];
  fileErrors: { file: string; error: string }[];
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
  host?: string; port: number; pid: number; memoryMb: number; staticService: boolean; standalone: boolean; noBridge?: boolean;
  version: string; build?: string; onlinePlayers: number; maxPlayers: number; players: PlayerInfo[];
  tps?: number | null; mspt?: number | null; heapUsed: number; heapMax: number; cpu: number; rss: number;
  bridgeConnected: boolean; held?: boolean; properties?: Record<string, string>; bridgeOutdated?: boolean; bridgeVersion?: string | null; createdAt: number; startedAt: number; message?: string | null; exitCode?: number | null;
}

export interface Task {
  name: string;
  /** Separates groups of servers in the panel, e.g. "Freunde". Empty = main network. */
  category?: string;
  environment: string; version: string; build: string; customJar: string;
  memoryMb: number; minOnline: number; maxOnline: number; maxPlayers: number; startPort: number;
  staticServices: boolean; standalone: boolean;
  /** Ranks, network bans/mutes and the global template. Off = kept apart from the network. */
  networkFeatures?: boolean; enabled: boolean; maintenance: boolean; whitelist: boolean;
  fallback: boolean; fallbackPriority: number; templates: string[]; jvmPreset: string;
  jvmFlags: string[]; processArgs: string[]; javaRuntime: string; nodes: string[];
  environmentVariables: Record<string, string>; startOrder: number;
  /** Dynamic tasks: files/folders kept between starts. */
  persistentPaths?: string[];
  /** What plugins on this task's servers may do through the plugin API (panel grants, e.g. services.power@BedWars). */
  apiPermissions?: string[];
  databaseAccess?: boolean;
  autoScale: { enabled: boolean; playerThreshold: number; idleStopSeconds: number };
  autoRestart: { enabled: boolean; time: string; zone: string; days: number[]; warningSeconds: number; message: string; movePlayers: boolean; backup?: boolean };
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
export interface User { id: number; username: string; email: string; totpEnabled: boolean; disabled: boolean; createdAt: number; lastLoginAt?: number | null; roles: Role[];
  /** Tasks, wildcards and #categories the user is limited to. Empty = everything the roles allow. */
  access: string[] }
export interface PermissionDef { key: string; scope: "GLOBAL" | "TASK" | "TEMPLATE"; group: string; description: string }

export interface Me {
  id: number; username: string; totpEnabled: boolean; roles: { id: number; name: string; color: string }[];
  grants: string[]; admin: boolean; capabilities: Record<string, "all" | "some" | "none">; require2fa: boolean;
  /** Own access limit; empty = none. */
  access?: string[];
  /** Task and template permissions per name, worked out by the server. */
  taskAccess?: Record<string, string[]>;
  templateAccess?: Record<string, string[]>;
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

import { createContext, useCallback, useContext, useEffect, useState, type ReactNode } from "react";
import { api, type Me } from "./api";
import { live } from "./live";

export interface Status {
  setupRequired: boolean;
  authenticated: boolean;
  version: string;
  networkName: string;
  user?: Me;
}

interface AuthValue {
  status: Status | null;
  me: Me | null;
  refresh: () => Promise<void>;
  logout: () => Promise<void>;
  setMe: (me: Me) => void;
}

const AuthContext = createContext<AuthValue>(null as unknown as AuthValue);

export function AuthProvider({ children }: { children: ReactNode }) {
  const [status, setStatus] = useState<Status | null>(null);

  const refresh = useCallback(async () => {
    try {
      setStatus(await api.get<Status>("/api/auth/status"));
    } catch {
      setStatus({ setupRequired: false, authenticated: false, version: "?", networkName: "NexoNet" });
    }
  }, []);

  useEffect(() => {
    refresh();
    const onUnauthorized = () => refresh();
    window.addEventListener("nexonet:unauthorized", onUnauthorized);
    return () => window.removeEventListener("nexonet:unauthorized", onUnauthorized);
  }, [refresh]);

  useEffect(() => {
    if (status?.authenticated) live.start();
    else live.stop();
  }, [status?.authenticated]);

  const logout = useCallback(async () => {
    await api.post("/api/auth/logout").catch(() => undefined);
    live.stop();
    await refresh();
  }, [refresh]);

  const setMe = useCallback((me: Me) => {
    setStatus((s) => (s ? { ...s, authenticated: true, setupRequired: false, user: me } : s));
  }, []);

  return (
    <AuthContext.Provider value={{ status, me: status?.user ?? null, refresh, logout, setMe }}>
      {children}
    </AuthContext.Provider>
  );
}

export function useAuth() {
  return useContext(AuthContext);
}

/* ------------------------------------------------------------------ permission matching (mirrors PermissionSet.java) */

function keyMatches(grantKey: string, key: string) {
  if (grantKey === key) return true;
  if (grantKey.endsWith(".*")) return key.startsWith(grantKey.slice(0, -1));
  return false;
}

function scopeMatches(pattern: string, value: string) {
  if (!pattern.includes("*")) return pattern.toLowerCase() === value.toLowerCase();
  const regex = new RegExp(
    "^" + pattern.split("*").map((p) => p.replace(/[.+?^${}()|[\]\\]/g, "\\$&")).join(".*") + "$",
    "i",
  );
  return regex.test(value);
}

/** True when the user holds {@code key} for {@code scope} (or globally when scope is omitted). */
export function can(me: Me | null, key: string, scope?: string): boolean {
  if (!me) return false;
  for (const grant of me.grants) {
    if (grant === "*") return true;
    const at = grant.indexOf("@");
    const grantKey = at < 0 ? grant : grant.slice(0, at);
    if (!keyMatches(grantKey, key)) continue;
    if (at < 0) return true;
    if (scope !== undefined && scopeMatches(grant.slice(at + 1), scope)) return true;
  }
  return false;
}

export function canAny(me: Me | null, key: string) {
  return !!me && (me.capabilities[key] === "all" || me.capabilities[key] === "some");
}

export function useCan() {
  const { me } = useAuth();
  return {
    can: (key: string, scope?: string) => can(me, key, scope),
    canAny: (key: string) => canAny(me, key),
    me,
  };
}

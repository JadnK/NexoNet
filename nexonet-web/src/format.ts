const numberFormat = new Intl.NumberFormat("de-DE");

export function num(value: number) {
  return numberFormat.format(value);
}

export function bytes(value: number) {
  if (!value || value < 0) return "0 B";
  const units = ["B", "KB", "MB", "GB", "TB"];
  let unit = 0;
  let v = value;
  while (v >= 1024 && unit < units.length - 1) {
    v /= 1024;
    unit++;
  }
  return `${v.toLocaleString("de-DE", { maximumFractionDigits: unit < 2 ? 0 : 1 })} ${units[unit]}`;
}

export function mb(value: number) {
  return value >= 1024 ? `${(value / 1024).toLocaleString("de-DE", { maximumFractionDigits: 1 })} GB` : `${value} MB`;
}

export function duration(ms: number) {
  if (!ms || ms < 0) return "–";
  const s = Math.floor(ms / 1000);
  const d = Math.floor(s / 86400);
  const h = Math.floor((s % 86400) / 3600);
  const m = Math.floor((s % 3600) / 60);
  if (d > 0) return `${d} T ${h} Std`;
  if (h > 0) return `${h} Std ${m} Min`;
  if (m > 0) return `${m} Min`;
  return `${s} s`;
}

export function since(ts?: number | null) {
  if (!ts) return "–";
  return duration(Date.now() - ts);
}

export function relTime(ts?: number | null) {
  if (!ts) return "nie";
  const diff = Date.now() - ts;
  if (diff < 45_000) return "gerade eben";
  if (diff < 3_600_000) return `vor ${Math.round(diff / 60_000)} Min`;
  if (diff < 86_400_000) return `vor ${Math.round(diff / 3_600_000)} Std`;
  return dateTime(ts);
}

export function dateTime(ts?: number | null) {
  if (!ts) return "–";
  return new Date(ts).toLocaleString("de-DE", { dateStyle: "short", timeStyle: "short" });
}

export function clock(ts: number) {
  return new Date(ts).toLocaleTimeString("de-DE", { hour: "2-digit", minute: "2-digit" });
}

export function percent(value: number) {
  return `${Math.round(value * 100)} %`;
}

export function compact(value: number) {
  if (value >= 1_000_000) return `${(value / 1_000_000).toLocaleString("de-DE", { maximumFractionDigits: 1 })} Mio.`;
  if (value >= 10_000) return `${Math.round(value / 1000)} Tsd.`;
  return num(value);
}

/** CPU share (0–1) as percent; older worker nodes reported per core, so it is capped at 100. */
export function cpuPercent(value: number) {
  return `${Math.round(Math.min(1, Math.max(0, value)) * 100)} %`;
}

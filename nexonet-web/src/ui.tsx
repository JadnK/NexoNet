import {
  createContext,
  useCallback,
  useContext,
  useEffect,
  useRef,
  useState,
  type ReactNode,
} from "react";
import type { ServiceState } from "./api";

/* ------------------------------------------------------------------ lamps & states */

export type LampColor = "green" | "yellow" | "red" | "white" | "off";

export function Lamp({ color, blink, title }: { color: LampColor; blink?: boolean; title?: string }) {
  return <span className={`lamp ${color}${blink ? " blink" : ""}`} title={title} aria-hidden={!title} />;
}

const STATES: Record<ServiceState, { label: string; color: LampColor; blink?: boolean }> = {
  PREPARING: { label: "Vorbereitung", color: "yellow", blink: true },
  STARTING: { label: "Startet", color: "yellow", blink: true },
  RUNNING: { label: "Läuft", color: "green" },
  STOPPING: { label: "Stoppt", color: "yellow" },
  STOPPED: { label: "Gestoppt", color: "off" },
  CRASHED: { label: "Abgestürzt", color: "red" },
};

export function stateInfo(state: ServiceState) {
  return STATES[state] ?? { label: state, color: "off" as LampColor };
}

export function StateLabel({ state }: { state: ServiceState }) {
  const info = stateInfo(state);
  return (
    <span className="state">
      <Lamp color={info.color} blink={info.blink} />
      {info.label}
    </span>
  );
}

/* ------------------------------------------------------------------ page structure */

export function PageHeader({
  title,
  sub,
  crumb,
  actions,
}: {
  title: ReactNode;
  sub?: ReactNode;
  crumb?: ReactNode;
  actions?: ReactNode;
}) {
  useEffect(() => {
    if (typeof title === "string") document.title = `${title} · NexoNet`;
  }, [title]);
  return (
    <div className="page-head">
      <div className="titles">
        {crumb && <span className="crumb">{crumb}</span>}
        <h1>{title}</h1>
        {sub && <div className="sub">{sub}</div>}
      </div>
      {actions && <div className="actions">{actions}</div>}
    </div>
  );
}

export function Empty({ title, children, action }: { title: string; children?: ReactNode; action?: ReactNode }) {
  return (
    <div className="empty">
      <h3>{title}</h3>
      {children && <p style={{ margin: "0 auto" }}>{children}</p>}
      {action}
    </div>
  );
}

export function Notice({ kind, children }: { kind?: "info" | "error"; children: ReactNode }) {
  return (
    <div className={`notice ${kind ?? ""}`}>
      <div>{children}</div>
    </div>
  );
}

export function Field({
  label,
  hint,
  error,
  children,
}: {
  label: ReactNode;
  hint?: ReactNode;
  error?: string | null;
  children: ReactNode;
}) {
  return (
    <label className="field">
      <span className="label">{label}</span>
      {children}
      {hint && <span className="hint">{hint}</span>}
      {error && <span className="error">{error}</span>}
    </label>
  );
}

export function Check({
  checked,
  onChange,
  label,
  hint,
  disabled,
}: {
  checked: boolean;
  onChange: (value: boolean) => void;
  label: ReactNode;
  hint?: ReactNode;
  disabled?: boolean;
}) {
  return (
    <label className="check">
      <input type="checkbox" checked={checked} disabled={disabled} onChange={(e) => onChange(e.target.checked)} />
      <span>
        {label}
        {hint && <span className="hint">{hint}</span>}
      </span>
    </label>
  );
}

export function Tabs<T extends string>({
  tabs,
  value,
  onChange,
}: {
  tabs: { id: T; label: ReactNode; hidden?: boolean }[];
  value: T;
  onChange: (id: T) => void;
}) {
  return (
    <div className="tabs" role="tablist">
      {tabs
        .filter((t) => !t.hidden)
        .map((tab) => (
          <button
            key={tab.id}
            role="tab"
            aria-selected={tab.id === value}
            className={tab.id === value ? "active" : ""}
            onClick={() => onChange(tab.id)}
          >
            {tab.label}
          </button>
        ))}
    </div>
  );
}

export function Bar({ value, max }: { value: number; max: number }) {
  const ratio = max > 0 ? Math.min(1, value / max) : 0;
  const cls = ratio > 0.9 ? "bar crit" : ratio > 0.75 ? "bar warn" : "bar";
  return (
    <div className={cls} title={`${Math.round(ratio * 100)} %`}>
      <span style={{ width: `${ratio * 100}%` }} />
    </div>
  );
}

export function CopyField({ value }: { value: string }) {
  const [copied, setCopied] = useState(false);
  return (
    <div className="copy">
      <input readOnly value={value} onFocus={(e) => e.target.select()} />
      <button
        type="button"
        className="btn"
        onClick={() => {
          navigator.clipboard?.writeText(value);
          setCopied(true);
          setTimeout(() => setCopied(false), 1500);
        }}
      >
        {copied ? "Kopiert" : "Kopieren"}
      </button>
    </div>
  );
}

export function Sparkline({ values, max, width = 220, height = 42 }: { values: number[]; max?: number; width?: number; height?: number }) {
  if (values.length < 2) return <svg className="spark" width={width} height={height} />;
  const top = max ?? Math.max(...values, 0.0001);
  const step = width / (values.length - 1);
  const points = values.map((v, i) => [i * step, height - 2 - (Math.min(v, top) / top) * (height - 4)]);
  const line = points.map(([x, y], i) => `${i === 0 ? "M" : "L"}${x.toFixed(1)},${y.toFixed(1)}`).join(" ");
  return (
    <svg className="spark" width={width} height={height} viewBox={`0 0 ${width} ${height}`}>
      <path className="area" d={`${line} L${width},${height} L0,${height} Z`} />
      <path d={line} />
    </svg>
  );
}

/* ------------------------------------------------------------------ modal */

export function Modal({
  title,
  onClose,
  children,
  footer,
  wide,
}: {
  title: ReactNode;
  onClose: () => void;
  children: ReactNode;
  footer?: ReactNode;
  wide?: boolean;
}) {
  const ref = useRef<HTMLDivElement>(null);
  // Pages pass a new onClose on every render; keep the latest without re-running the effects.
  const close = useRef(onClose);
  close.current = onClose;

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => e.key === "Escape" && close.current();
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, []);

  // Focus once when the dialog opens – the first field of the body, not the close button.
  useEffect(() => {
    const dialog = ref.current;
    const target =
      dialog?.querySelector<HTMLElement>(".modal-body input:not([disabled]), .modal-body select, .modal-body textarea") ??
      dialog?.querySelector<HTMLElement>(".modal-foot .btn.primary");
    target?.focus();
  }, []);
  return (
    <div className="modal-backdrop" onMouseDown={(e) => e.target === e.currentTarget && onClose()}>
      <div className={`modal${wide ? " wide" : ""}`} role="dialog" aria-modal="true" ref={ref}>
        <div className="modal-head">
          <h2>{title}</h2>
          <button className="btn ghost icon" onClick={onClose} aria-label="Schließen">
            ✕
          </button>
        </div>
        <div className="modal-body">{children}</div>
        {footer && <div className="modal-foot">{footer}</div>}
      </div>
    </div>
  );
}

/* ------------------------------------------------------------------ toasts & confirm */

interface Toast {
  id: number;
  text: string;
  error?: boolean;
}

interface ConfirmRequest {
  title: string;
  text: ReactNode;
  confirm: string;
  danger?: boolean;
  resolve: (ok: boolean) => void;
}

interface FeedbackValue {
  toast: (text: string, error?: boolean) => void;
  fail: (error: unknown) => void;
  confirm: (options: { title: string; text: ReactNode; confirm: string; danger?: boolean }) => Promise<boolean>;
}

const FeedbackContext = createContext<FeedbackValue>(null as unknown as FeedbackValue);

export function FeedbackProvider({ children }: { children: ReactNode }) {
  const [toasts, setToasts] = useState<Toast[]>([]);
  const [request, setRequest] = useState<ConfirmRequest | null>(null);
  const counter = useRef(0);

  const toast = useCallback((text: string, error?: boolean) => {
    const id = ++counter.current;
    setToasts((list) => [...list, { id, text, error }]);
    setTimeout(() => setToasts((list) => list.filter((t) => t.id !== id)), error ? 7000 : 3500);
  }, []);

  const fail = useCallback(
    (error: unknown) => toast(error instanceof Error ? error.message : String(error), true),
    [toast],
  );

  const confirm = useCallback(
    (options: { title: string; text: ReactNode; confirm: string; danger?: boolean }) =>
      new Promise<boolean>((resolve) => setRequest({ ...options, resolve })),
    [],
  );

  const close = (ok: boolean) => {
    request?.resolve(ok);
    setRequest(null);
  };

  return (
    <FeedbackContext.Provider value={{ toast, fail, confirm }}>
      {children}
      <div className="toasts" aria-live="polite">
        {toasts.map((t) => (
          <div key={t.id} className={`toast${t.error ? " error" : ""}`}>
            {t.text}
          </div>
        ))}
      </div>
      {request && (
        <Modal
          title={request.title}
          onClose={() => close(false)}
          footer={
            <>
              <button className="btn ghost" onClick={() => close(false)}>
                Abbrechen
              </button>
              <button className={`btn ${request.danger ? "danger" : "primary"}`} onClick={() => close(true)}>
                {request.confirm}
              </button>
            </>
          }
        >
          <div>{request.text}</div>
        </Modal>
      )}
    </FeedbackContext.Provider>
  );
}

export function useFeedback() {
  return useContext(FeedbackContext);
}

/* ------------------------------------------------------------------ data loading */

/** Loads data once (and again on reload()); keeps the old value while reloading. */
export function useLoad<T>(loader: () => Promise<T>, deps: unknown[] = []) {
  const [data, setData] = useState<T | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [loading, setLoading] = useState(true);
  const loaderRef = useRef(loader);
  loaderRef.current = loader;

  const reload = useCallback(async () => {
    setLoading(true);
    try {
      setData(await loaderRef.current());
      setError(null);
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e));
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    reload();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, deps);

  return { data, error, loading, reload, setData };
}

export function Loading({ what }: { what?: string }) {
  return <p className="muted">{what ?? "Lade"} …</p>;
}

/* ------------------------------------------------------------------ brand */

export function SignalMark({ size = 28 }: { size?: number }) {
  return (
    <svg width={size} height={size} viewBox="0 0 32 32" aria-hidden="true">
      <rect x="14.5" y="7" width="3" height="20" fill="#c9d1cb" />
      <rect x="9" y="3" width="14" height="15" rx="7" fill="#2e3538" stroke="#c9d1cb" strokeWidth="1.5" />
      <circle cx="16" cy="7.8" r="2.4" fill="#e3b23c" />
      <circle cx="16" cy="13.2" r="2.4" fill="#4fb36a" />
      <rect x="9" y="26" width="14" height="2" fill="#c9d1cb" />
    </svg>
  );
}


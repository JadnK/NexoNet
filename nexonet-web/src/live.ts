import { useEffect, useRef, useState } from "react";
import { api, enc } from "./api";

type Listener = (data: unknown, backlog: boolean) => void;

/**
 * HTTP equivalents of live topics. While the WebSocket is down (blocked by a proxy,
 * firewall or antivirus), the panel polls these so lists and consoles keep working.
 */
function fallbackUrl(topic: string): { url: string; backlog: boolean } | null {
  if (topic === "services") return { url: "/api/services", backlog: false };
  if (topic === "nodes") return { url: "/api/nodes", backlog: false };
  if (topic.startsWith("console:")) {
    return { url: `/api/services/${enc(topic.slice("console:".length))}/console?lines=1000`, backlog: true };
  }
  return null;
}

const POLL_MS = 3000;

/**
 * One WebSocket per tab for live updates. Components subscribe to topics; the socket
 * reconnects on its own and re-subscribes everything that is still in use.
 */
class LiveClient {
  private socket: WebSocket | null = null;
  private listeners = new Map<string, Set<Listener>>();
  private statusListeners = new Set<(connected: boolean) => void>();
  private retry = 1000;
  private connected = false;
  private stopped = true;
  private failedOnce = false;
  /** HTTP polling delivers data while the socket is down. */
  private polling = false;
  private openedOnce = false;
  private closeCode: number | undefined;
  private pollTimer: number | null = null;
  private lastPolled = new Map<string, string>();
  /** Last full state of state topics, so a second subscriber does not wait for the next change. */
  private lastState = new Map<string, unknown>();

  start() {
    if (!this.stopped) return;
    this.stopped = false;
    this.connect();
    this.pollTimer = window.setInterval(() => this.poll(), POLL_MS);
  }

  stop() {
    this.stopped = true;
    this.socket?.close();
    this.socket = null;
    if (this.pollTimer !== null) window.clearInterval(this.pollTimer);
    this.pollTimer = null;
  }

  /** Fetches subscribed topics over HTTP – only while the WebSocket is not connected. */
  private poll(only?: string) {
    if (this.connected || this.stopped) return;
    for (const topic of only ? [only] : [...this.listeners.keys()]) {
      const fallback = fallbackUrl(topic);
      if (!fallback) continue;
      api
        .get<unknown>(fallback.url)
        .then((data) => {
          if (this.connected) return;
          if (!this.polling) {
            this.polling = true;
            this.notify();
          }
          const json = JSON.stringify(data);
          if (this.lastPolled.get(topic) === json) return;
          this.lastPolled.set(topic, json);
          this.deliver(topic, data, fallback.backlog);
        })
        .catch(() => undefined);
    }
  }

  private connect() {
    if (this.stopped) return;
    const protocol = location.protocol === "https:" ? "wss" : "ws";
    const socket = new WebSocket(`${protocol}://${location.host}/api/ws`);
    this.socket = socket;
    socket.onopen = () => {
      this.retry = 1000;
      this.openedOnce = true;
      this.closeCode = undefined;
      this.setConnected(true);
      for (const topic of this.listeners.keys()) {
        if (topic !== "error") socket.send(JSON.stringify({ op: "sub", topic }));
      }
    };
    socket.onmessage = (event) => {
      try {
        const message = JSON.parse(event.data as string) as { topic: string; data: unknown; backlog?: boolean };
        this.deliver(message.topic.toLowerCase(), message.data, !!message.backlog);
      } catch {
        /* ignore malformed messages */
      }
    };
    socket.onclose = (event) => {
      this.closeCode = event.code;
      this.setConnected(false);
      if (!this.failedOnce) {
        this.failedOnce = true;
        this.poll();
      }
      if (this.socket === socket && !this.stopped) {
        setTimeout(() => this.connect(), this.retry);
        this.retry = Math.min(15000, this.retry * 2);
      }
    };
  }

  private deliver(topic: string, data: unknown, backlog: boolean) {
    if (topic === "services" || topic === "nodes") this.lastState.set(topic, data);
    this.listeners.get(topic)?.forEach((listener) => listener(data, backlog));
  }

  private setConnected(value: boolean) {
    this.connected = value;
    if (value) {
      this.lastPolled.clear();
      this.polling = false;
    }
    this.notify();
  }

  private notify() {
    this.statusListeners.forEach((l) => l(this.connected));
  }

  /** What the status lamp shows: live socket, HTTP polling in its place, or still connecting – and why. */
  info(): LiveInfo {
    let hint = "Live-Verbindung wird aufgebaut";
    if (this.closeCode === 4003) {
      hint = "Der Server lehnt die Live-Verbindung ab: Origin passt nicht zum Host. Hinter einem Reverse-Proxy den Host-Header weitergeben oder web.trustForwardedHeaders aktivieren.";
    } else if (this.closeCode === 4001) {
      hint = "Sitzung abgelaufen – bitte neu anmelden.";
    } else if (!this.openedOnce && this.failedOnce) {
      hint = "Der WebSocket kommt nicht durch, meist wegen des Reverse-Proxys. Nginx Proxy Manager: beim Proxy-Host „Websockets Support“ einschalten. Bis dahin aktualisiert das Panel alle paar Sekunden.";
    }
    return { connected: this.connected, polling: !this.connected && this.polling, hint };
  }

  isConnected() {
    return this.connected;
  }

  onStatus(listener: (connected: boolean) => void) {
    this.statusListeners.add(listener);
    return () => {
      this.statusListeners.delete(listener);
    };
  }

  subscribe(topic: string, listener: Listener) {
    const key = topic.toLowerCase();
    let set = this.listeners.get(key);
    if (!set) {
      set = new Set();
      this.listeners.set(key, set);
      if (this.socket?.readyState === WebSocket.OPEN && key !== "error") {
        this.socket.send(JSON.stringify({ op: "sub", topic: key }));
      }
    }
    set.add(listener);
    if (this.lastState.has(key)) listener(this.lastState.get(key), false);
    if (this.failedOnce && !this.connected) {
      // New page while the socket is down: show data right away instead of after the next tick.
      this.lastPolled.delete(key);
      this.poll(key);
    }
    return () => {
      const current = this.listeners.get(key);
      if (!current) return;
      current.delete(listener);
      if (current.size === 0) {
        this.listeners.delete(key);
        if (this.socket?.readyState === WebSocket.OPEN && key !== "error") {
          this.socket.send(JSON.stringify({ op: "unsub", topic: key }));
        }
      }
    };
  }

  command(service: string, line: string) {
    if (this.socket?.readyState === WebSocket.OPEN) {
      this.socket.send(JSON.stringify({ op: "cmd", service, line }));
      return true;
    }
    return false;
  }
}

export const live = new LiveClient();

/** Latest value of a topic (e.g. "services"), with an initial value until the first update. */
export function useLive<T>(topic: string | null, initial: T): T {
  const [value, setValue] = useState<T>(initial);
  useEffect(() => {
    if (!topic) return;
    return live.subscribe(topic, (data) => setValue(data as T));
  }, [topic]);
  return value;
}

/** Calls the handler for every message of a topic (consoles, jobs). */
export function useLiveEvents(topic: string | null, handler: Listener) {
  const ref = useRef(handler);
  ref.current = handler;
  useEffect(() => {
    if (!topic) return;
    return live.subscribe(topic, (data, backlog) => ref.current(data, backlog));
  }, [topic]);
}

export interface LiveInfo {
  connected: boolean;
  /** Not live, but the panel gets data by polling. */
  polling: boolean;
  hint: string;
}

export function useLiveStatus(): LiveInfo {
  const [info, setInfo] = useState(() => live.info());
  useEffect(() => live.onStatus(() => setInfo(live.info())), []);
  return info;
}

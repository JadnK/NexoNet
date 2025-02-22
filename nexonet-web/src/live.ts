import { useEffect, useRef, useState } from "react";

type Listener = (data: unknown, backlog: boolean) => void;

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

  start() {
    if (!this.stopped) return;
    this.stopped = false;
    this.connect();
  }

  stop() {
    this.stopped = true;
    this.socket?.close();
    this.socket = null;
  }

  private connect() {
    if (this.stopped) return;
    const protocol = location.protocol === "https:" ? "wss" : "ws";
    const socket = new WebSocket(`${protocol}://${location.host}/api/ws`);
    this.socket = socket;
    socket.onopen = () => {
      this.retry = 1000;
      this.setConnected(true);
      for (const topic of this.listeners.keys()) {
        if (topic !== "error") socket.send(JSON.stringify({ op: "sub", topic }));
      }
    };
    socket.onmessage = (event) => {
      try {
        const message = JSON.parse(event.data as string) as { topic: string; data: unknown; backlog?: boolean };
        this.listeners.get(message.topic.toLowerCase())?.forEach((listener) => listener(message.data, !!message.backlog));
      } catch {
        /* ignore malformed messages */
      }
    };
    socket.onclose = () => {
      this.setConnected(false);
      if (this.socket === socket && !this.stopped) {
        setTimeout(() => this.connect(), this.retry);
        this.retry = Math.min(15000, this.retry * 2);
      }
    };
  }

  private setConnected(value: boolean) {
    this.connected = value;
    this.statusListeners.forEach((l) => l(value));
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

export function useLiveStatus() {
  const [connected, setConnected] = useState(live.isConnected());
  useEffect(() => live.onStatus(setConnected), []);
  return connected;
}

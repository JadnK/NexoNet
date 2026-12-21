import { useEffect, useRef, useState } from "react";
import { Terminal as XTerm } from "@xterm/xterm";
import { FitAddon } from "@xterm/addon-fit";
import "@xterm/xterm/css/xterm.css";
import { api, enc } from "../api";
import { live, useLiveEvents, useLiveStatus } from "../live";
import { useFeedback } from "../ui";

interface Completions {
  commands: string[];
  players: string[];
  services: string[];
}

/** Commands that take a server name: their arguments complete server names first. */
const SERVER_ARGS = new Set(["server", "send", "connect", "stop", "start"]);

/** Live console of a service with command input, history (↑/↓) and Tab completion. */
export default function Terminal({ service, canCommand }: { service: string; canCommand: boolean }) {
  const host = useRef<HTMLDivElement>(null);
  const term = useRef<XTerm | null>(null);
  const [line, setLine] = useState("");
  const history = useRef<string[]>([]);
  const position = useRef(-1);
  const { fail } = useFeedback();
  const completions = useRef<{ at: number; data: Completions } | null>(null);
  /** Tab cycling: the line before the word, the matches and which one is shown. */
  const cycle = useRef<{ head: string; matches: string[]; index: number } | null>(null);
  const [suggestions, setSuggestions] = useState<{ list: string[]; active: number } | null>(null);
  const [viewers, setViewers] = useState<string[]>([]);
  const liveStatus = useLiveStatus();

  useEffect(() => setViewers([]), [service]);
  useEffect(() => {
    if (!liveStatus.connected) setViewers([]);
  }, [liveStatus.connected]);
  useLiveEvents(`console-viewers:${service}`, (data) => setViewers(data as string[]));

  const loadCompletions = async (): Promise<Completions> => {
    const cached = completions.current;
    if (cached && Date.now() - cached.at < 15_000) return cached.data;
    try {
      const data = await api.get<Completions>(`/api/services/${enc(service)}/completions`);
      completions.current = { at: Date.now(), data };
      return data;
    } catch {
      return cached?.data ?? { commands: [], players: [], services: [] };
    }
  };

  useEffect(() => {
    completions.current = null;
    cycle.current = null;
    setSuggestions(null);
  }, [service]);

  const complete = async (backwards: boolean) => {
    if (cycle.current && cycle.current.matches.length > 1) {
      const c = cycle.current;
      c.index = (c.index + (backwards ? -1 : 1) + c.matches.length) % c.matches.length;
      setLine(c.head + c.matches[c.index]);
      setSuggestions({ list: c.matches, active: c.index });
      return;
    }
    const data = await loadCompletions();
    const split = line.lastIndexOf(" ");
    const head = line.slice(0, split + 1);
    const word = line.slice(split + 1);
    const words = head.trim().split(/\s+/).filter(Boolean);
    const first = words.length === 0;
    const command = (words[0] ?? "").replace(/^\//, "").toLowerCase();
    const pool = first
      ? data.commands.filter((c) => !c.includes(":"))
      : SERVER_ARGS.has(command)
        ? [...data.services, ...data.players]
        : [...data.players, ...data.services];
    const lower = word.toLowerCase();
    const matches = [...new Set(pool.filter((c) => c.toLowerCase().startsWith(lower)))];
    if (matches.length === 0) {
      setSuggestions(null);
      return;
    }
    if (matches.length === 1) {
      setLine(head + matches[0] + " ");
      cycle.current = null;
      setSuggestions(null);
      return;
    }
    // Several: show them and fill in the first – further Tabs cycle through.
    cycle.current = { head, matches, index: 0 };
    setLine(head + matches[0]);
    setSuggestions({ list: matches, active: 0 });
  };

  useEffect(() => {
    const terminal = new XTerm({
      convertEol: true,
      disableStdin: true,
      fontFamily: '"JetBrains Mono", ui-monospace, monospace',
      fontSize: 13,
      lineHeight: 1.25,
      scrollback: 5000,
      cursorStyle: "bar",
      cursorInactiveStyle: "none",
      theme: {
        background: "#121516",
        foreground: "#d6dbd4",
        selectionBackground: "rgba(227,178,60,0.35)",
        black: "#1f2426",
        red: "#e06a56",
        green: "#6cc483",
        yellow: "#e3b23c",
        blue: "#7fa7c9",
        magenta: "#c49bd6",
        cyan: "#76c2c2",
        white: "#d6dbd4",
      },
    });
    const fit = new FitAddon();
    terminal.loadAddon(fit);
    terminal.open(host.current!);
    fit.fit();
    term.current = terminal;
    const observer = new ResizeObserver(() => {
      try {
        fit.fit();
      } catch {
        /* hidden */
      }
    });
    observer.observe(host.current!);
    return () => {
      observer.disconnect();
      terminal.dispose();
      term.current = null;
    };
  }, [service]);

  useLiveEvents(`console:${service}`, (data, backlog) => {
    const lines = data as string[];
    const terminal = term.current;
    if (!terminal) return;
    if (backlog) terminal.reset();
    for (const text of lines) {
      const highlighted = text.startsWith("[NexoNet]")
        ? `\x1b[33m${text}\x1b[0m`
        : text.startsWith("> ")
          ? `\x1b[36m${text}\x1b[0m`
          : text;
      terminal.writeln(highlighted);
    }
  });

  const send = async () => {
    const command = line.trim();
    if (!command) return;
    history.current = [command, ...history.current.filter((h) => h !== command)].slice(0, 50);
    position.current = -1;
    setLine("");
    if (!live.command(service, command)) {
      try {
        await api.post(`/api/services/${enc(service)}/command`, { line: command });
      } catch (e) {
        fail(e);
      }
    }
  };

  return (
    <div className="console">
      <div className="small muted" aria-live="polite">
        {liveStatus.connected ? `Schauen zu: ${viewers.join(", ") || "–"}` : "Zuschauer nur bei Live-Verbindung verfügbar"}
      </div>
      <div className="console-screen" ref={host} />
      {suggestions && (
        <div className="console-suggestions" role="listbox" aria-label="Vorschläge">
          {suggestions.list.slice(0, 40).map((s, i) => (
            <button
              key={s}
              type="button"
              role="option"
              aria-selected={i === suggestions.active}
              className={i === suggestions.active ? "on" : undefined}
              onMouseDown={(e) => {
                e.preventDefault();
                const head = cycle.current?.head ?? "";
                setLine(head + s + " ");
                cycle.current = null;
                setSuggestions(null);
              }}
            >
              {s}
            </button>
          ))}
          {suggestions.list.length > 40 && <span className="faint">+{suggestions.list.length - 40}</span>}
        </div>
      )}
      <div className="console-input">
        <span aria-hidden="true">&gt;</span>
        <input
          value={line}
          disabled={!canCommand}
          placeholder={canCommand ? "Befehl eingeben, z. B. list – Tab vervollständigt" : "Keine Berechtigung für Befehle"}
          aria-label="Konsolenbefehl"
          onChange={(e) => {
            setLine(e.target.value);
            cycle.current = null;
            setSuggestions(null);
          }}
          onKeyDown={(e) => {
            if (e.key === "Tab") {
              e.preventDefault();
              complete(e.shiftKey);
              return;
            }
            if (e.key === "Escape" && suggestions) {
              cycle.current = null;
              setSuggestions(null);
              return;
            }
            if (e.key === "Enter") {
              cycle.current = null;
              setSuggestions(null);
              send();
            }
            if (e.key === "ArrowUp" && history.current.length) {
              position.current = Math.min(history.current.length - 1, position.current + 1);
              setLine(history.current[position.current]);
              e.preventDefault();
            }
            if (e.key === "ArrowDown") {
              position.current = Math.max(-1, position.current - 1);
              setLine(position.current < 0 ? "" : history.current[position.current]);
              e.preventDefault();
            }
          }}
        />
      </div>
    </div>
  );
}

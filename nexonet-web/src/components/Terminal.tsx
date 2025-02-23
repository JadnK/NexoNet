import { useEffect, useRef, useState } from "react";
import { Terminal as XTerm } from "@xterm/xterm";
import { FitAddon } from "@xterm/addon-fit";
import "@xterm/xterm/css/xterm.css";
import { api, enc } from "../api";
import { live, useLiveEvents } from "../live";
import { useFeedback } from "../ui";

/** Live console of a service with command input and history (↑/↓). */
export default function Terminal({ service, canCommand }: { service: string; canCommand: boolean }) {
  const host = useRef<HTMLDivElement>(null);
  const term = useRef<XTerm | null>(null);
  const [line, setLine] = useState("");
  const history = useRef<string[]>([]);
  const position = useRef(-1);
  const { fail } = useFeedback();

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
      <div className="console-screen" ref={host} />
      <div className="console-input">
        <span aria-hidden="true">&gt;</span>
        <input
          value={line}
          disabled={!canCommand}
          placeholder={canCommand ? "Befehl eingeben, z. B. list" : "Keine Berechtigung für Befehle"}
          aria-label="Konsolenbefehl"
          onChange={(e) => setLine(e.target.value)}
          onKeyDown={(e) => {
            if (e.key === "Enter") send();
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

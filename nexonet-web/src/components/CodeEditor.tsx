import { useEffect, useRef } from "react";
import { EditorView, basicSetup } from "codemirror";
import { EditorState, type Extension } from "@codemirror/state";
import { keymap } from "@codemirror/view";
import { json } from "@codemirror/lang-json";
import { yaml } from "@codemirror/lang-yaml";
import { StreamLanguage, HighlightStyle, syntaxHighlighting } from "@codemirror/language";
import { properties } from "@codemirror/legacy-modes/mode/properties";
import { toml } from "@codemirror/legacy-modes/mode/toml";
import { shell } from "@codemirror/legacy-modes/mode/shell";
import { tags } from "@lezer/highlight";

function language(path: string): Extension[] {
  const lower = path.toLowerCase();
  if (lower.endsWith(".yml") || lower.endsWith(".yaml")) return [yaml()];
  if (lower.endsWith(".json") || lower.endsWith(".json5") || lower.endsWith(".mcmeta")) return [json()];
  if (lower.endsWith(".properties") || lower.endsWith(".txt") && lower.includes("eula")) return [StreamLanguage.define(properties)];
  if (lower.endsWith(".toml")) return [StreamLanguage.define(toml)];
  if (lower.endsWith(".sh")) return [StreamLanguage.define(shell)];
  return [];
}

const theme = EditorView.theme(
  {
    "&": { height: "100%", backgroundColor: "#15191a", color: "#dce1da", fontSize: "13px" },
    ".cm-content": { fontFamily: '"JetBrains Mono", ui-monospace, monospace', caretColor: "#e3b23c" },
    ".cm-gutters": { backgroundColor: "#1a1f20", color: "#5f6b66", border: "none" },
    ".cm-activeLine": { backgroundColor: "rgba(255,255,255,0.03)" },
    ".cm-activeLineGutter": { backgroundColor: "rgba(255,255,255,0.04)", color: "#c9d1cb" },
    "&.cm-focused .cm-selectionBackground, .cm-selectionBackground": { backgroundColor: "rgba(227,178,60,0.25) !important" },
    ".cm-cursor": { borderLeftColor: "#e3b23c" },
    ".cm-matchingBracket": { backgroundColor: "rgba(227,178,60,0.2)", outline: "none" },
  },
  { dark: true },
);

const highlight = HighlightStyle.define([
  { tag: [tags.propertyName, tags.definition(tags.propertyName), tags.attributeName], color: "#9fc3dd" },
  { tag: [tags.string, tags.special(tags.string)], color: "#b5d49a" },
  { tag: [tags.number, tags.bool, tags.null, tags.atom], color: "#e3b23c" },
  { tag: [tags.comment, tags.lineComment], color: "#6b7873", fontStyle: "italic" },
  { tag: [tags.keyword, tags.operator], color: "#d79a8c" },
  { tag: [tags.heading, tags.meta], color: "#c9d1cb", fontWeight: "600" },
]);

/** CodeMirror editor for config files. Ctrl/Cmd+S triggers onSave. */
export default function CodeEditor({
  path,
  value,
  onChange,
  onSave,
  readOnly,
}: {
  path: string;
  value: string;
  onChange: (value: string) => void;
  onSave?: () => void;
  readOnly?: boolean;
}) {
  const host = useRef<HTMLDivElement>(null);
  const changeRef = useRef(onChange);
  const saveRef = useRef(onSave);
  changeRef.current = onChange;
  saveRef.current = onSave;

  useEffect(() => {
    const view = new EditorView({
      parent: host.current!,
      state: EditorState.create({
        doc: value,
        extensions: [
          basicSetup,
          theme,
          syntaxHighlighting(highlight),
          ...language(path),
          EditorState.readOnly.of(!!readOnly),
          keymap.of([
            {
              key: "Mod-s",
              preventDefault: true,
              run: () => {
                saveRef.current?.();
                return true;
              },
            },
          ]),
          EditorView.updateListener.of((update) => {
            if (update.docChanged) changeRef.current(update.state.doc.toString());
          }),
        ],
      }),
    });
    return () => view.destroy();
    // The editor is recreated per file; later value changes come from the editor itself.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [path, readOnly]);

  return <div className="editor-body" ref={host} />;
}

import type { ReactNode } from "react";
import Sortable from "../Sortable";
import { StylePicker } from "./Pickers";
import type { BotButton } from "./types";

/** Buttons under a message: drag to reorder, colour, emoji and text – plus whatever each kind needs. */
export default function ButtonList<T extends BotButton>({
  items,
  onChange,
  make,
  max = 25,
  addLabel = "Button hinzufügen",
  extra,
  label = "Button",
}: {
  items: T[];
  onChange: (items: T[]) => void;
  make: () => T;
  max?: number;
  addLabel?: string;
  extra?: (item: T, set: (patch: Partial<T>) => void, index: number) => ReactNode;
  label?: string;
}) {
  return (
    <div className="button-list">
      <Sortable
        items={items}
        label={label}
        onChange={onChange}
        render={(item, index, handle) => {
          const set = (patch: Partial<T>) => onChange(items.map((b, i) => (i === index ? { ...b, ...patch } : b)));
          return (
            <div className="button-row">
              <div className="button-row-main">
                {handle}
                <input className="emoji-input" aria-label="Emoji" placeholder="🙂" value={item.emoji} maxLength={60}
                  onChange={(e) => set({ emoji: e.target.value.trim() } as Partial<T>)} />
                <input aria-label="Text" placeholder="Text" value={item.label} maxLength={80}
                  onChange={(e) => set({ label: e.target.value } as Partial<T>)} />
                <StylePicker value={item.style} onChange={(style) => set({ style } as Partial<T>)} />
                <button type="button" className="btn small ghost icon" aria-label={`${label} entfernen`}
                  onClick={() => onChange(items.filter((_, i) => i !== index))}>×</button>
              </div>
              {extra && <div className="button-row-extra">{extra(item, set, index)}</div>}
            </div>
          );
        }}
      />
      {items.length < max && (
        <div>
          <button type="button" className="btn small" onClick={() => onChange([...items, make()])}>{addLabel}</button>
        </div>
      )}
    </div>
  );
}

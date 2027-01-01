import { useRef, useState, type KeyboardEvent, type PointerEvent, type ReactNode } from "react";

/**
 * A list whose entries are moved by dragging the handle – with a mouse, a finger or the arrow keys.
 * The list changes while dragging, so what you see is where it lands.
 */
export default function Sortable<T>({
  items,
  onChange,
  render,
  label,
}: {
  items: T[];
  onChange: (items: T[]) => void;
  render: (item: T, index: number, handle: ReactNode) => ReactNode;
  /** What one entry is called, for screen readers ("Feld", "Button"). */
  label: string;
}) {
  const rows = useRef<(HTMLDivElement | null)[]>([]);
  const [dragging, setDragging] = useState<number | null>(null);
  const current = useRef<{ index: number; list: T[] } | null>(null);

  const move = (list: T[], from: number, to: number) => {
    const next = list.slice();
    const [item] = next.splice(from, 1);
    next.splice(to, 0, item);
    return next;
  };

  const start = (index: number, e: PointerEvent<HTMLButtonElement>) => {
    if (e.button !== 0) return;
    e.preventDefault();
    e.currentTarget.setPointerCapture(e.pointerId);
    current.current = { index, list: items };
    setDragging(index);
  };

  const drag = (e: PointerEvent<HTMLButtonElement>) => {
    const state = current.current;
    if (!state) return;
    const y = e.clientY;
    let target = state.index;
    for (let i = 0; i < state.list.length; i++) {
      const box = rows.current[i]?.getBoundingClientRect();
      if (!box) continue;
      const middle = box.top + box.height / 2;
      if (i < state.index && y < middle) {
        target = i;
        break;
      }
      if (i > state.index && y > middle) target = i;
    }
    if (target !== state.index) {
      const next = move(state.list, state.index, target);
      current.current = { index: target, list: next };
      setDragging(target);
      onChange(next);
    }
  };

  const end = () => {
    current.current = null;
    setDragging(null);
  };

  const key = (index: number, e: KeyboardEvent<HTMLButtonElement>) => {
    const to = e.key === "ArrowUp" ? index - 1 : e.key === "ArrowDown" ? index + 1 : -1;
    if (to < 0 || to >= items.length) return;
    e.preventDefault();
    onChange(move(items, index, to));
    requestAnimationFrame(() => rows.current[to]?.querySelector<HTMLButtonElement>(".drag-handle")?.focus());
  };

  return (
    <div className="sortable">
      {items.map((item, index) => {
        const handle = (
          <button
            type="button"
            className="drag-handle"
            aria-label={`${label} ${index + 1} verschieben (Pfeiltasten)`}
            title="Ziehen zum Verschieben"
            onPointerDown={(e) => start(index, e)}
            onPointerMove={drag}
            onPointerUp={end}
            onPointerCancel={end}
            onKeyDown={(e) => key(index, e)}
          >
            <svg width="10" height="16" viewBox="0 0 10 16" aria-hidden="true">
              {[2, 8, 14].map((y) => (
                <g key={y}>
                  <circle cx="2.5" cy={y} r="1.5" />
                  <circle cx="7.5" cy={y} r="1.5" />
                </g>
              ))}
            </svg>
          </button>
        );
        return (
          <div
            key={index}
            ref={(el) => {
              rows.current[index] = el;
            }}
            className={`sortable-row${dragging === index ? " dragging" : ""}`}
          >
            {render(item, index, handle)}
          </div>
        );
      })}
    </div>
  );
}

import { useEffect, useRef, type ClipboardEvent, type KeyboardEvent } from "react";

/**
 * Six single-digit boxes for a 2FA code. Typing moves on, backspace moves back, pasting fills all.
 * `value` keeps a space for an empty box in the middle; use {@link codeDigits} before sending it.
 */
export default function CodeInput({
  value,
  onChange,
  onComplete,
  autoFocus,
  disabled,
  length = 6,
}: {
  value: string;
  onChange: (value: string) => void;
  onComplete?: (value: string) => void;
  autoFocus?: boolean;
  disabled?: boolean;
  length?: number;
}) {
  const boxes = useRef<(HTMLInputElement | null)[]>([]);
  const digits = Array.from({ length }, (_, i) => (value[i] ?? "").trim());
  const emit = (next: string[]) => onChange(next.map((d) => d || " ").join("").trimEnd());

  useEffect(() => {
    if (autoFocus) boxes.current[0]?.focus();
  }, [autoFocus]);

  const focus = (i: number) => {
    const box = boxes.current[Math.max(0, Math.min(length - 1, i))];
    box?.focus();
    box?.select();
  };

  const set = (from: number, typed: string) => {
    const clean = typed.replace(/\D/g, "");
    if (!clean) return;
    const next = digits.slice();
    for (let k = 0; k < clean.length && from + k < length; k++) next[from + k] = clean[k];
    emit(next);
    focus(from + clean.length);
    if (!next.includes("")) onComplete?.(next.join(""));
  };

  const onKey = (i: number, e: KeyboardEvent<HTMLInputElement>) => {
    if (e.key === "Backspace") {
      e.preventDefault();
      const next = digits.slice();
      if (next[i]) {
        next[i] = "";
      } else if (i > 0) {
        next[i - 1] = "";
        focus(i - 1);
      }
      emit(next);
    } else if (e.key === "ArrowLeft") {
      e.preventDefault();
      focus(i - 1);
    } else if (e.key === "ArrowRight") {
      e.preventDefault();
      focus(i + 1);
    }
  };

  const onPaste = (i: number, e: ClipboardEvent<HTMLInputElement>) => {
    e.preventDefault();
    set(i, e.clipboardData.getData("text"));
  };

  return (
    <div className="code-input" role="group" aria-label="Sechsstelliger Code">
      {digits.map((d, i) => (
        <input
          key={i}
          ref={(el) => {
            boxes.current[i] = el;
          }}
          value={d}
          disabled={disabled}
          inputMode="numeric"
          autoComplete={i === 0 ? "one-time-code" : "off"}
          aria-label={`Ziffer ${i + 1}`}
          maxLength={i === 0 ? length : 1}
          onFocus={(e) => e.target.select()}
          onKeyDown={(e) => onKey(i, e)}
          onPaste={(e) => onPaste(i, e)}
          onChange={(e) => {
            const typed = e.target.value.replace(d, "") || e.target.value;
            set(i, typed);
          }}
        />
      ))}
    </div>
  );
}

/** The digits of a CodeInput value, without the gaps. */
export function codeDigits(value: string) {
  return value.replace(/\D/g, "");
}

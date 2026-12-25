import type { ReactNode } from "react";

const signs = { good: "✓", warning: "!", bad: "✕", quiet: "·" };

/** A state is a sign and a word. The colour only repeats it. */
export function Status({ kind, children }: { kind: keyof typeof signs; children: ReactNode }) {
  return (
    <span className={`status ${kind}`}>
      <span aria-hidden="true">{signs[kind]}</span> {children}
    </span>
  );
}

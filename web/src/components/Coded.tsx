import { labelOf } from "../lib/format";

/** Russian name of a code with the code itself kept small and muted (also in the tooltip). */
export function Coded({ dict, code, className }: { dict: Record<string, string>; code?: string | null; className?: string }) {
  if (!code) return <>—</>;
  const name = labelOf(dict, code);
  if (name === code) return <span className={className}>{code}</span>;
  return (
    <span className={className} title={code}>
      {name} <small className="code-small" data-testid="code-small">{code}</small>
    </span>
  );
}

export function Transition({ from, to, states }: { from?: string | null; to?: string | null; states: Record<string, string> }) {
  if (!from && !to) return null;
  return (
    <span>
      <Coded dict={states} code={from} /> → <Coded dict={states} code={to} />
    </span>
  );
}

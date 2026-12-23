import type { UserStatus } from "../api/types";

export const ACCEPTED_HINT_FALLBACK =
  "Внешняя система получила задание, ждём результат. «Выполнено» появится, когда придёт результат.";

/**
 * Initiator-facing status (D02). Colour comes from `tone`. The "accepted by external system" badge
 * is never green: if the server ever sent tone=success for it, it is shown as info.
 */
export function StatusBadge({ status, showHint = true }: { status: UserStatus; showHint?: boolean }) {
  const accepted = status.code === "ACCEPTED_BY_EXTERNAL";
  const tone = accepted && status.tone === "success" ? "info" : status.tone;
  const hint = accepted ? (status.hint ?? ACCEPTED_HINT_FALLBACK) : status.hint;
  return (
    <span className="status-wrap">
      <span className={`badge badge-${tone}`} data-testid="status-badge" data-tone={tone} data-code={status.code}>
        {status.label}
      </span>
      {showHint && hint && (
        <span className="status-hint" data-testid="status-hint">
          {hint}
        </span>
      )}
    </span>
  );
}

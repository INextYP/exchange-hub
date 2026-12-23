import { useState, type ReactNode } from "react";
import { actionErrorText } from "../lib/errors";
import { ApiError } from "../api/client";

export type ActionDialogProps = {
  title: string;
  children?: ReactNode;
  commentLabel?: string;
  /** false = no comment field at all */
  withComment?: boolean;
  /** minimal length of the comment, 0 = optional */
  minLength?: number;
  confirmLabel: string;
  danger?: boolean;
  onConfirm: (comment: string) => Promise<unknown>;
  onClose: () => void;
  /** called after a 409 so the caller can refetch */
  onStale?: () => void;
};

export function ActionDialog({
  title,
  children,
  commentLabel = "Комментарий",
  withComment = true,
  minLength = 5,
  confirmLabel,
  danger,
  onConfirm,
  onClose,
  onStale,
}: ActionDialogProps) {
  const [comment, setComment] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const tooShort = withComment && comment.trim().length < minLength;

  async function submit() {
    setBusy(true);
    setError(null);
    try {
      await onConfirm(comment.trim());
      onClose();
    } catch (e) {
      setError(actionErrorText(e));
      if (e instanceof ApiError && e.status === 409) onStale?.();
    } finally {
      setBusy(false);
    }
  }

  return (
    <div className="overlay">
      <div className="dialog" role="dialog" aria-modal="true" aria-label={title}>
        <h2>{title}</h2>
        {children}
        {withComment && (
          <label className="field">
            <span>
              {commentLabel}
              {minLength > 0 ? ` (обязательно, не короче ${minLength} символов)` : ""}
            </span>
            <textarea
              value={comment}
              maxLength={500}
              onChange={(e) => setComment(e.target.value)}
              rows={3}
              aria-label={commentLabel}
            />
          </label>
        )}
        {error && (
          <p className="error" role="alert">
            {error}
          </p>
        )}
        <div className="dialog-actions">
          <button type="button" onClick={onClose} disabled={busy}>
            Отмена
          </button>
          <button
            type="button"
            className={danger ? "danger" : "primary"}
            onClick={submit}
            disabled={busy || tooShort}
          >
            {confirmLabel}
          </button>
        </div>
      </div>
    </div>
  );
}

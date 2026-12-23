import { useEffect, useState, type FormEvent } from "react";
import { Link, useLocation, useNavigate } from "react-router-dom";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { api } from "../api/endpoints";
import { ApiError } from "../api/client";
import type { OperationType, TaskInput } from "../api/types";
import { newUuid } from "../lib/uuid";
import { OPERATION_LABELS } from "../lib/format";

const REF_RE = /^[A-Za-z0-9-]{3,64}$/;
const AMOUNT_RE = /^[0-9]{1,8}(\.[0-9]{1,2})?$/;

export const KEY_REUSED_TEXT =
  "Эта форма уже отправлена с другими данными; откройте форму заново.";
export const RETRY_TEXT =
  "Не удалось получить ответ. Нажмите «Отправить» ещё раз: повтор уйдёт с тем же ключом, задание не создастся дважды.";

function useDebounced<T>(value: T, ms: number): T {
  const [v, setV] = useState(value);
  useEffect(() => {
    const t = setTimeout(() => setV(value), ms);
    return () => clearTimeout(t);
  }, [value, ms]);
  return v;
}

export type NewTaskFormProps = {
  prefill?: Partial<TaskInput>;
  onCreated: (taskId: string) => void;
};

/**
 * D01. The Idempotency-Key is generated when the form opens and stays the same for every retry of
 * this submission. A new key is made only after success or when the user reopens the form.
 */
export function NewTaskForm({ prefill, onCreated }: NewTaskFormProps) {
  const qc = useQueryClient();
  const [key, setKey] = useState(() => newUuid());
  const [operationType, setOperationType] = useState<OperationType>(prefill?.operationType ?? "ISSUE_CERTIFICATE");
  const [reference, setReference] = useState(prefill?.reference ?? "");
  const [amount, setAmount] = useState(prefill?.amount ?? "");
  const [comment, setComment] = useState(prefill?.comment ?? "");
  const [error, setError] = useState<string | null>(null);
  const [keyReused, setKeyReused] = useState(false);
  const [fieldErrors, setFieldErrors] = useState<string[]>([]);

  const refOk = REF_RE.test(reference);
  const amountOk = amount === "" || AMOUNT_RE.test(amount);
  const valid = refOk && amountOk;

  const input: TaskInput = {
    operationType,
    reference,
    amount: amount === "" ? null : amount,
    comment: comment === "" ? null : comment,
  };
  const debounced = useDebounced(input, 400);
  const debouncedOk = REF_RE.test(debounced.reference) && (debounced.amount == null || AMOUNT_RE.test(debounced.amount));

  // Soft hint only: the result never feeds into the submit button state.
  const similar = useQuery({
    queryKey: ["similar", debounced],
    queryFn: () => api.findSimilar(debounced),
    enabled: debouncedOk,
    retry: false,
    staleTime: 0,
  });

  const create = useMutation({
    mutationFn: () => api.createTask(key, input),
    onSuccess: (res) => {
      setKey(newUuid()); // next task, next key
      void qc.invalidateQueries({ queryKey: ["tasks"] });
      void qc.invalidateQueries({ queryKey: ["counter"] });
      onCreated(res.task.id);
    },
    onError: (e) => {
      setFieldErrors([]);
      if (e instanceof ApiError && e.status === 422 && e.code === "IDEMPOTENCY_KEY_REUSED") {
        setKeyReused(true);
        setError(KEY_REUSED_TEXT);
      } else if (e instanceof ApiError && (e.status === 422 || e.status === 400)) {
        setError(e.detail ?? "Проверьте поля формы.");
        setFieldErrors(e.errors.map((x) => `${x.field ?? ""}: ${x.message ?? ""}`));
      } else {
        // network error or 5xx: keep the key, the retry is the same request
        setError(RETRY_TEXT);
      }
    },
  });

  function submit(e: FormEvent) {
    e.preventDefault();
    if (!valid || create.isPending) return;
    setError(null);
    create.mutate();
  }

  function reopen() {
    setKey(newUuid());
    setKeyReused(false);
    setError(null);
    create.reset();
  }

  const hints = similar.data ?? [];

  return (
    <form className="card form" onSubmit={submit} noValidate>
      <h1>Новое задание</h1>
      <label className="field">
        <span>Тип операции</span>
        <select value={operationType} onChange={(e) => setOperationType(e.target.value as OperationType)} aria-label="Тип операции">
          {(Object.keys(OPERATION_LABELS) as OperationType[]).map((t) => (
            <option key={t} value={t}>
              {OPERATION_LABELS[t]}
            </option>
          ))}
        </select>
      </label>
      <label className="field">
        <span>Ссылка (3–64 символа: латиница, цифры, дефис)</span>
        <input value={reference} onChange={(e) => setReference(e.target.value)} aria-label="Ссылка" maxLength={64} />
        {reference !== "" && !refOk && <small className="error">Допустимы латиница, цифры и дефис, 3–64 символа</small>}
      </label>
      <label className="field">
        <span>Сумма (необязательно)</span>
        <input value={amount} onChange={(e) => setAmount(e.target.value)} aria-label="Сумма" inputMode="decimal" />
        {!amountOk && <small className="error">Число до 8 знаков, до 2 знаков после точки</small>}
      </label>
      <label className="field">
        <span>Комментарий (необязательно)</span>
        <textarea value={comment} onChange={(e) => setComment(e.target.value)} aria-label="Комментарий" rows={3} maxLength={500} />
      </label>

      {hints.length > 0 && (
        <div className="banner banner-info" data-testid="similar-hint" role="status">
          {hints.map((h) => (
            <p key={h.taskId}>
              Похожее задание создано {h.minutesAgo} мин назад — <Link to={`/tasks/${h.taskId}`}>открыть</Link>. Если это
              другое поручение, просто отправьте.
            </p>
          ))}
        </div>
      )}

      {error && (
        <div className="banner banner-danger" role="alert">
          <p>{error}</p>
          {fieldErrors.map((f) => (
            <p key={f}>{f}</p>
          ))}
          {keyReused && (
            <button type="button" onClick={reopen}>
              Открыть форму заново
            </button>
          )}
        </div>
      )}

      <button type="submit" className="primary" disabled={!valid || create.isPending || keyReused}>
        {create.isPending ? "Отправляем…" : "Отправить"}
      </button>
    </form>
  );
}

export function NewTaskPage() {
  const loc = useLocation();
  const nav = useNavigate();
  const prefill = (loc.state as { prefill?: Partial<TaskInput> } | null)?.prefill;
  // key = location.key: reopening the form (also «по образцу») remounts it with a fresh Idempotency-Key
  return <NewTaskForm key={loc.key} prefill={prefill} onCreated={(id) => nav(`/tasks/${id}`)} />;
}

import { useState } from "react";
import { Link, useNavigate, useParams } from "react-router-dom";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { api } from "../api/endpoints";
import { ApiError } from "../api/client";
import { StatusBadge } from "../components/StatusBadge";
import { DemoMarker } from "../components/DemoMarker";
import { OPERATION_LABELS, fmtDate } from "../lib/format";
import { actionErrorText } from "../lib/errors";
import { POLL_MS } from "../lib/polling";

/** Initiator card: plain language only, no technical details. */
export function TaskCardPage() {
  const { taskId = "" } = useParams();
  const nav = useNavigate();
  const qc = useQueryClient();
  const [error, setError] = useState<string | null>(null);
  const q = useQuery({
    queryKey: ["tasks", "one", taskId],
    queryFn: () => api.getTask(taskId),
    refetchInterval: POLL_MS,
    retry: false,
  });
  const ack = useMutation({
    mutationFn: (version: number) => api.acknowledgeRejection(taskId, version),
    onSuccess: () => {
      setError(null);
      void qc.invalidateQueries({ queryKey: ["tasks"] });
      void qc.invalidateQueries({ queryKey: ["counter"] });
    },
    onError: (e) => {
      setError(actionErrorText(e));
      void qc.invalidateQueries({ queryKey: ["tasks", "one", taskId] });
    },
  });

  if (q.isError) {
    const notFound = q.error instanceof ApiError && q.error.status === 404;
    return (
      <div className="card">
        <h1>{notFound ? "Задание не найдено" : "Не удалось загрузить задание"}</h1>
        <Link to="/tasks">К моим заданиям</Link>
      </div>
    );
  }
  const t = q.data;
  if (!t) return <p className="muted">Загрузка…</p>;
  const s = t.userStatus;

  return (
    <div className="card">
      <h1>
        {OPERATION_LABELS[t.operationType]} · {t.reference}
      </h1>
      <DemoMarker task={t} />
      <div className="status-line">
        <StatusBadge status={s} />
      </div>
      {s.reason && (
        <p>
          <strong>Причина:</strong> {s.reason}
        </p>
      )}
      {s.delayNotice && <p className="banner banner-warning">{s.delayNotice}</p>}
      {s.actionHint && <p className="banner banner-info">{s.actionHint}</p>}
      <dl className="kv">
        <dt>Сумма</dt>
        <dd>{t.amount ?? "—"}</dd>
        <dt>Комментарий</dt>
        <dd>{t.comment ?? "—"}</dd>
        <dt>Создано</dt>
        <dd>{fmtDate(t.createdAt)}</dd>
      </dl>

      {t.state === "REJECTED" && (
        <div className="actions">
          <button
            type="button"
            className="primary"
            onClick={() =>
              nav("/tasks/new", {
                state: {
                  prefill: {
                    operationType: t.operationType,
                    reference: t.reference,
                    amount: t.amount,
                    comment: t.comment,
                  },
                },
              })
            }
          >
            Создать новое по образцу
          </button>
          {s.actionRequired && (
            <button type="button" onClick={() => ack.mutate(t.version)} disabled={ack.isPending}>
              Принять к сведению
            </button>
          )}
        </div>
      )}
      {error && (
        <p className="error" role="alert">
          {error}
        </p>
      )}

      <h2>Хронология</h2>
      <ul className="timeline">
        {(t.timeline ?? []).map((e, i) => (
          <li key={i}>
            <span className="muted">{fmtDate(e.at)}</span> {e.text}
          </li>
        ))}
      </ul>
    </div>
  );
}

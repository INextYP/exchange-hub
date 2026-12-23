import { useState } from "react";
import { Link } from "react-router-dom";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { api } from "../api/endpoints";
import type { ReconciliationAction, ReconciliationItem } from "../api/types";
import { useAuth } from "../auth";
import { ActionDialog } from "../components/ActionDialog";
import { Coded } from "../components/Coded";
import { DISCREPANCY_LABELS, EXTERNAL_STATE_LABELS, RECON_ACTION_LABELS, STATE_LABELS, fmtDate, fmtTime } from "../lib/format";
import { actionErrorText } from "../lib/errors";

/** How often the page asks for the running reconciliation. */
const RECON_POLL_MS = 1000;

export function ReconciliationPage() {
  const { user } = useAuth();
  const canAct = user?.role === "OPERATOR";
  const qc = useQueryClient();
  const [dlg, setDlg] = useState<{ item: ReconciliationItem; action: ReconciliationAction } | null>(null);
  const [error, setError] = useState<string | null>(null);
  // H30: the run is a background job; while it is RUNNING the page asks again until it is COMPLETED or FAILED; H31: the table is always the last completed run, the attempt is one line above it
  const q = useQuery({
    queryKey: ["reconciliation", "latest"],
    queryFn: api.latestReconciliation,
    refetchInterval: (query) => (query.state.data?.currentAttempt?.status === "RUNNING" ? RECON_POLL_MS : false),
  });
  const start = useMutation({
    mutationFn: api.startReconciliation,
    onSuccess: () => {
      setError(null);
      void qc.invalidateQueries({ queryKey: ["reconciliation"] });
    },
    onError: (e) => {
      setError(actionErrorText(e));
      void qc.invalidateQueries({ queryKey: ["reconciliation"] }); // "already running": show that run
    },
  });
  const run = q.data?.lastCompleted ?? null;
  const attempt = q.data?.currentAttempt ?? null;
  const running = attempt?.status === "RUNNING";
  return (
    <div>
      <h1>Сверка</h1>
      {canAct ? (
        <button type="button" className="primary" onClick={() => start.mutate()} disabled={start.isPending || running}>
          {start.isPending || running ? "Идёт сверка…" : "Запустить сверку"}
        </button>
      ) : (
        <p className="muted">Режим просмотра: запускать сверку и разбирать расхождения может оператор.</p>
      )}
      {error && (
        <p className="error" role="alert">
          {error}
        </p>
      )}
      {q.isSuccess && !run && !attempt && <p className="muted">Сверок ещё не было</p>}
      {running && attempt && (
        <p role="status" data-testid="recon-running">
          Идёт сверка… (запустил {attempt.startedBy} в {fmtTime(attempt.startedAt)}). Страница обновится сама, когда она закончится; новую сверку до этого запустить нельзя.
          {run ? " Ниже результат последней завершённой сверки." : ""}
        </p>
      )}
      {attempt?.status === "FAILED" && (
        <p className="error" role="alert" data-testid="recon-failed">
          Последний запуск не удался: {attempt.failure ?? "причина не записана"} ({fmtTime(attempt.finishedAt ?? attempt.startedAt)}).
          {run ? " Ниже результат последней завершённой сверки, её расхождения остаются открытыми." : " Запустите сверку заново."}
        </p>
      )}
      {run && (
        <>
          <p>
            Запущена {fmtDate(run.startedAt)} ({run.startedBy}), завершена {fmtDate(run.finishedAt)}. Проверено: {run.checked}, совпало:{" "}
            {run.matched ?? "—"}, расхождений: {run.items.length}.
          </p>
          <table className="table">
            <thead>
              <tr>
                <th>Задание</th>
                <th>Расхождение</th>
                <th>У нас</th>
                <th>У внешней</th>
                <th>Исполнений</th>
                <th>Действия</th>
              </tr>
            </thead>
            <tbody>
              {run.items.map((i) => (
                <tr key={i.id} data-testid="recon-item" data-type={i.type}>
                  <td>
                    <Link to={`/operator/tasks/${i.taskId}`}>{i.taskId.slice(0, 8)}…</Link>
                  </td>
                  <td>{DISCREPANCY_LABELS[i.type] ?? i.type}</td>
                  <td>
                    <Coded dict={STATE_LABELS} code={i.ourState} />
                  </td>
                  <td>{i.externalState ? <Coded dict={EXTERNAL_STATE_LABELS} code={i.externalState} /> : "нет такой операции"}</td>
                  <td>{i.externalExecutionCount ?? "—"}</td>
                  <td>
                    {i.resolvedAction ? (
                      <span className="muted">
                        {RECON_ACTION_LABELS[i.resolvedAction] ?? i.resolvedAction} · {i.resolvedBy} · {fmtDate(i.resolvedAt)}
                      </span>
                    ) : canAct ? (
                      i.suggestedActions.map((a) => (
                        <button key={a} type="button" onClick={() => setDlg({ item: i, action: a })}>
                          {RECON_ACTION_LABELS[a] ?? a}
                        </button>
                      ))
                    ) : (
                      <span className="muted">только просмотр</span>
                    )}
                  </td>
                </tr>
              ))}
              {run.items.length === 0 && (
                <tr>
                  <td colSpan={6} className="muted">
                    Расхождений нет
                  </td>
                </tr>
              )}
            </tbody>
          </table>
        </>
      )}
      {dlg && (
        <ActionDialog
          title={RECON_ACTION_LABELS[dlg.action] ?? dlg.action}
          confirmLabel="Выполнить"
          minLength={dlg.action === "ACKNOWLEDGE" ? 5 : 0}
          commentLabel={dlg.action === "ACKNOWLEDGE" ? "Комментарий" : "Комментарий (необязательно)"}
          onConfirm={async (c) => {
            await api.actOnReconciliationItem(dlg.item.id, dlg.action, dlg.item.taskVersion ?? 0, c);
            void qc.invalidateQueries({ queryKey: ["reconciliation"] });
          }}
          onClose={() => setDlg(null)}
          onStale={() => void qc.invalidateQueries({ queryKey: ["reconciliation"] })}
        >
          <p>
            Перед применением сервер заново запросит статус у внешней системы. Если задание изменилось, действие будет отклонено — запустите
            сверку заново.
          </p>
        </ActionDialog>
      )}
    </div>
  );
}

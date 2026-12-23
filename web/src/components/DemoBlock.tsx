import { Link } from "react-router-dom";
import { useMutation, useQuery } from "@tanstack/react-query";
import { useState } from "react";
import { api } from "../api/endpoints";
import { ApiError } from "../api/client";
import type { TaskView } from "../api/types";
import { actionErrorText } from "../lib/errors";
import { POLL_MS } from "../lib/polling";

export const FORGET_404_TEXT = "Внешняя система ещё не знает это задание";

export function forgetErrorText(e: unknown): string {
  return e instanceof ApiError && e.status === 404 ? FORGET_404_TEXT : actionErrorText(e);
}

function Executions({ taskId }: { taskId: string }) {
  const q = useQuery({
    queryKey: ["demo", "executions", taskId],
    queryFn: () => api.demoExecutions(taskId),
    refetchInterval: POLL_MS,
    retry: false,
  });
  if (q.isError) return <p className="muted">Счётчик исполнений у эмулятора пока недоступен.</p>;
  if (!q.data) return <p className="muted">Счётчик исполнений загружается…</p>;
  return (
    <p data-testid="execution-counter">
      Эмулятор сообщает: исполнений <strong>{q.data.executionCount}</strong>, отправок <strong>{q.data.submissions}</strong>
      {q.data.executedAt ? ` (исполнено ${new Date(q.data.executedAt).toLocaleString("ru-RU")})` : ""}. Операция исполняется не больше
      одного раза, сколько бы раз ни приходила отправка.
    </p>
  );
}

/**
 * Demo helpers for a scenario task: the emulator's execution counter and, for MISSING_EXTERNALLY,
 * «Забыть во внешней системе». Shared by the demo page and the operator card (H21).
 */
export function DemoBlock({ taskId, scenario }: { taskId: string; scenario: TaskView["demoScenario"] }) {
  const [forgotten, setForgotten] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const details = useQuery({
    queryKey: ["operator", "task", taskId],
    queryFn: () => api.getDetails(taskId),
    refetchInterval: POLL_MS,
    retry: false,
  });
  const state = details.data?.task.state;
  const canForget = state === "ACCEPTED" || state === "COMPLETED";
  const forget = useMutation({
    mutationFn: () => api.forgetDemoOperation(taskId),
    onSuccess: () => {
      setForgotten(true);
      setError(null);
    },
    onError: (e) => setError(forgetErrorText(e)),
  });
  return (
    <div data-testid="demo-block">
      <Executions taskId={taskId} />
      {scenario === "MISSING_EXTERNALLY" && (
        <div className="actions">
          <button type="button" onClick={() => forget.mutate()} disabled={!canForget || forget.isPending || forgotten}>
            Забыть во внешней системе
          </button>
          {!canForget && !forgotten && <span className="muted">Станет доступна, когда задание получит статус «Принято».</span>}
          {forgotten && (
            <span>
              Готово. Теперь <Link to="/reconciliation">запустите сверку</Link>.
            </span>
          )}
          {!forgotten && canForget && (
            <span className="muted">
              После этого — <Link to="/reconciliation">Сверка</Link>.
            </span>
          )}
        </div>
      )}
      {error && (
        <p className="error" role="alert">
          {error}
        </p>
      )}
    </div>
  );
}

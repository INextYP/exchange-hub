import { useState } from "react";
import { Link } from "react-router-dom";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { api } from "../api/endpoints";
import { ApiError } from "../api/client";
import type { DemoFaults, DemoScenario, DemoScenarioRun } from "../api/types";
import { actionErrorText } from "../lib/errors";
import { POLL_MS } from "../lib/polling";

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

function ScenarioCard({ s }: { s: DemoScenario }) {
  const qc = useQueryClient();
  const [run, setRun] = useState<DemoScenarioRun | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [forgotten, setForgotten] = useState(false);
  const exec = useMutation({
    mutationFn: () => api.runDemoScenario(s.id),
    onSuccess: (r) => {
      setRun(r);
      setError(null);
      setForgotten(false);
      void qc.invalidateQueries({ queryKey: ["demo", "faults"] });
      void qc.invalidateQueries({ queryKey: ["queue"] });
      void qc.invalidateQueries({ queryKey: ["counter"] });
    },
    onError: (e) => setError(actionErrorText(e)),
  });
  const forget = useMutation({
    mutationFn: (taskId: string) => api.forgetDemoOperation(taskId),
    onSuccess: () => setForgotten(true),
    onError: (e) => setError(actionErrorText(e)),
  });
  return (
    <div className="card" data-testid={`scenario-${s.id}`}>
      <h2>{s.title}</h2>
      <p className="muted">Демонстрирует {s.decision}</p>
      <p>{s.description}</p>
      <button type="button" className="primary" onClick={() => exec.mutate()} disabled={exec.isPending}>
        {exec.isPending ? "Запускаем…" : "Запустить"}
      </button>
      {error && (
        <p className="error" role="alert">
          {error}
        </p>
      )}
      {run && (
        <div className="scenario-result">
          {run.message && <p className="banner banner-info">{run.message}</p>}
          <h3>Что смотреть дальше</h3>
          <ol>
            {s.watch.map((w, i) => (
              <li key={i}>{w}</li>
            ))}
          </ol>
          {run.taskId && (
            <>
              <p>
                <Link to={`/operator/tasks/${run.taskId}`}>Открыть карточку созданного задания</Link>
              </p>
              <Executions taskId={run.taskId} />
              {s.id === "MISSING_EXTERNALLY" && (
                <div className="actions">
                  <button type="button" onClick={() => forget.mutate(run.taskId!)} disabled={forget.isPending || forgotten}>
                    Забыть во внешней системе
                  </button>
                  {forgotten && (
                    <span>
                      Готово. Теперь <Link to="/reconciliation">запустите сверку</Link>.
                    </span>
                  )}
                </div>
              )}
            </>
          )}
          {s.id === "GARBAGE_MESSAGE" && (
            <p>
              Сообщение доставляется в фоне: загляните в <Link to="/operator/quarantine">Карантин</Link>.
            </p>
          )}
        </div>
      )}
    </div>
  );
}

const FAULT_FIELDS: { key: keyof DemoFaults; label: string; bool?: boolean }[] = [
  { key: "unavailable", label: "Внешняя система недоступна", bool: true },
  { key: "loseResponseNext", label: "Потерять ответ (следующих N)" },
  { key: "loseResponseDelayMs", label: "Задержка перед потерей ответа, мс" },
  { key: "rejectContentNext", label: "Отказ по содержанию (следующих N)" },
  { key: "duplicateDeliveryNext", label: "Дублировать доставку (следующих N)" },
  { key: "resultDelayMs", label: "Задержка результата, мс" },
  { key: "reorderNext", label: "Переставить сообщения (следующих N)" },
  { key: "dropResultNext", label: "Потерять результат (следующих N)" },
  { key: "rateLimitNext", label: "Ограничение частоты 429 (следующих N)" },
  { key: "executionDelayMs", label: "Задержка исполнения, мс" },
];

function DevBlock() {
  const qc = useQueryClient();
  const q = useQuery({ queryKey: ["demo", "faults"], queryFn: api.getDemoFaults, retry: false });
  const [draft, setDraft] = useState<DemoFaults | null>(null);
  const [msg, setMsg] = useState<string | null>(null);
  const faults = draft ?? q.data ?? {};
  const save = useMutation({
    mutationFn: (f: DemoFaults) => api.setDemoFaults(f),
    onSuccess: (f) => {
      setDraft(null);
      setMsg("Сохранено");
      qc.setQueryData(["demo", "faults"], f);
    },
    onError: (e) => setMsg(actionErrorText(e)),
  });
  const garbage = useMutation({
    mutationFn: api.injectGarbage,
    onSuccess: () => setMsg("Битое сообщение запланировано"),
    onError: (e) => setMsg(actionErrorText(e)),
  });
  return (
    <details className="card">
      <summary>Для разработчика: ручные переключатели сбоев</summary>
      <div className="faults">
        {FAULT_FIELDS.map((f) => (
          <label key={f.key} className={f.bool ? "check" : "field"}>
            {f.bool ? (
              <input
                type="checkbox"
                checked={!!faults[f.key]}
                onChange={(e) => setDraft({ ...faults, [f.key]: e.target.checked })}
              />
            ) : null}
            <span>{f.label}</span>
            {!f.bool && (
              <input
                type="number"
                min={0}
                value={Number(faults[f.key] ?? 0)}
                onChange={(e) => setDraft({ ...faults, [f.key]: Math.max(0, Number(e.target.value) || 0) })}
              />
            )}
          </label>
        ))}
      </div>
      <div className="actions">
        <button type="button" className="primary" onClick={() => save.mutate(faults)} disabled={save.isPending}>
          Применить сбои
        </button>
        <button type="button" onClick={() => garbage.mutate()}>
          Подать битое сообщение
        </button>
      </div>
      {msg && <p className="muted">{msg}</p>}
    </details>
  );
}

export function DemoPage() {
  const qc = useQueryClient();
  const [msg, setMsg] = useState<string | null>(null);
  const q = useQuery({ queryKey: ["demo", "scenarios"], queryFn: api.demoScenarios, retry: false });
  const reset = useMutation({
    mutationFn: api.resetDemoFaults,
    onSuccess: (f) => {
      setMsg("Все сбои сброшены");
      qc.setQueryData(["demo", "faults"], f);
    },
    onError: (e) => setMsg(actionErrorText(e)),
  });
  if (q.isError) {
    const disabled = q.error instanceof ApiError && q.error.status === 404;
    return (
      <div className="card">
        <h1>Демо-сценарии</h1>
        <p>{disabled ? "Демо-режим выключен (DEMO_ENABLED)." : "Не удалось загрузить сценарии."}</p>
      </div>
    );
  }
  return (
    <div>
      <h1>Демо-сценарии</h1>
      <p>
        Каждая кнопка сама сбрасывает прежние сбои, включает нужный и создаёт задание от имени <code>initiator1</code>. Затем следуйте
        подсказкам «Что смотреть дальше».
      </p>
      <div className="actions">
        <button type="button" onClick={() => reset.mutate()} disabled={reset.isPending}>
          Сбросить сбои
        </button>
        {msg && <span className="muted">{msg}</span>}
      </div>
      {q.data?.map((s) => <ScenarioCard key={s.id} s={s} />)}
      <DevBlock />
    </div>
  );
}

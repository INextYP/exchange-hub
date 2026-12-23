import { useState } from "react";
import { Link } from "react-router-dom";
import { keepPreviousData, useQuery } from "@tanstack/react-query";
import { api } from "../api/endpoints";
import { Pagination } from "../components/Pagination";
import { Coded, Transition } from "../components/Coded";
import { AUDIT_ACTION_LABELS, STATE_LABELS, fmtDate } from "../lib/format";

const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

export function AuditPage() {
  const [draft, setDraft] = useState({ taskId: "", actor: "", from: "", to: "" });
  const [applied, setApplied] = useState(draft);
  const [page, setPage] = useState(0);
  const taskIdOk = applied.taskId === "" || UUID_RE.test(applied.taskId);
  const q = useQuery({
    queryKey: ["audit", applied, page],
    queryFn: () =>
      api.listAudit({
        page,
        size: 50,
        taskId: applied.taskId || undefined,
        actor: applied.actor || undefined,
        from: applied.from ? new Date(`${applied.from}T00:00:00`).toISOString() : undefined,
        to: applied.to ? new Date(`${applied.to}T23:59:59.999`).toISOString() : undefined,
      }),
    enabled: taskIdOk,
    placeholderData: keepPreviousData,
  });
  return (
    <div>
      <h1>Журнал аудита</h1>
      <form
        className="filters"
        onSubmit={(e) => {
          e.preventDefault();
          setPage(0);
          setApplied(draft);
        }}
      >
        <label className="field">
          <span>id задания</span>
          <input value={draft.taskId} onChange={(e) => setDraft({ ...draft, taskId: e.target.value.trim() })} />
        </label>
        <label className="field">
          <span>Кто</span>
          <input value={draft.actor} onChange={(e) => setDraft({ ...draft, actor: e.target.value })} />
        </label>
        <label className="field">
          <span>С</span>
          <input type="date" value={draft.from} onChange={(e) => setDraft({ ...draft, from: e.target.value })} />
        </label>
        <label className="field">
          <span>По</span>
          <input type="date" value={draft.to} onChange={(e) => setDraft({ ...draft, to: e.target.value })} />
        </label>
        <button type="submit" className="primary">
          Применить
        </button>
      </form>
      {!taskIdOk && <p className="error">id задания должен быть UUID</p>}
      <table className="table table-small">
        <thead>
          <tr>
            <th>Время</th>
            <th>Кто</th>
            <th>Действие</th>
            <th>Задание</th>
            <th>Переход</th>
            <th>Причина</th>
          </tr>
        </thead>
        <tbody>
          {q.data?.items.map((a) => (
            <tr key={a.id}>
              <td>{fmtDate(a.at)}</td>
              <td>{a.actor}</td>
              <td>
                <Coded dict={AUDIT_ACTION_LABELS} code={a.action} />
              </td>
              <td>{a.taskId ? <Link to={`/operator/tasks/${a.taskId}`}>{a.taskId.slice(0, 8)}…</Link> : ""}</td>
              <td>
                <Transition from={a.fromState} to={a.toState} states={STATE_LABELS} />
              </td>
              <td>{a.reason ?? ""}</td>
            </tr>
          ))}
        </tbody>
      </table>
      {q.data && <Pagination page={q.data.page} totalPages={q.data.totalPages} totalElements={q.data.totalElements} onPage={setPage} />}
    </div>
  );
}

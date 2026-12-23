import { useState } from "react";
import { Link } from "react-router-dom";
import { keepPreviousData, useQuery } from "@tanstack/react-query";
import { api } from "../api/endpoints";
import type { ProblemKind } from "../api/types";
import { Pagination } from "../components/Pagination";
import { OPERATION_LABELS, PROBLEM_LABELS, fmtAge } from "../lib/format";
import { POLL_MS } from "../lib/polling";

export function QueuePage() {
  const [page, setPage] = useState(0);
  const [problem, setProblem] = useState<ProblemKind | "">("");
  const q = useQuery({
    queryKey: ["queue", page, problem],
    queryFn: () => api.getQueue({ page, size: 20, problem: problem || undefined }),
    refetchInterval: POLL_MS,
    placeholderData: keepPreviousData,
  });
  return (
    <div>
      <h1>Очередь проблем</h1>
      <p>
        Открытый карантин: <Link to="/operator/quarantine">{q.data?.quarantineOpen ?? 0}</Link>
      </p>
      <label className="field inline">
        <span>Тип проблемы</span>
        <select
          value={problem}
          onChange={(e) => {
            setPage(0);
            setProblem(e.target.value as ProblemKind | "");
          }}
        >
          <option value="">Все</option>
          {(Object.keys(PROBLEM_LABELS) as ProblemKind[]).map((k) => (
            <option key={k} value={k}>
              {PROBLEM_LABELS[k]}
            </option>
          ))}
        </select>
      </label>
      <table className="table">
        <thead>
          <tr>
            <th>Задание</th>
            <th>Проблема</th>
            <th>Возраст</th>
            <th>Попыток</th>
            <th>Последняя ошибка</th>
          </tr>
        </thead>
        <tbody>
          {q.data?.items.map((i) => (
            <tr key={i.task.id}>
              <td>
                <Link to={`/operator/tasks/${i.task.id}`}>{i.task.reference}</Link>
                <div className="muted">{OPERATION_LABELS[i.task.operationType]}</div>
              </td>
              <td>
                {i.problems.map((p) => (
                  <span key={p} className="chip">
                    {PROBLEM_LABELS[p]}
                  </span>
                ))}
              </td>
              <td>{fmtAge(i.since)}</td>
              <td>{i.attempts ?? "—"}</td>
              <td>{i.lastError ?? "—"}</td>
            </tr>
          ))}
          {q.data && q.data.items.length === 0 && (
            <tr>
              <td colSpan={5} className="muted">
                Проблем нет
              </td>
            </tr>
          )}
        </tbody>
      </table>
      {q.data && (
        <Pagination page={q.data.page} totalPages={Math.ceil(q.data.totalElements / q.data.size)} totalElements={q.data.totalElements} onPage={setPage} />
      )}
    </div>
  );
}

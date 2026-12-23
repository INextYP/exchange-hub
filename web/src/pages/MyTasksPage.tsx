import { useState } from "react";
import { Link, useSearchParams } from "react-router-dom";
import { keepPreviousData, useQuery } from "@tanstack/react-query";
import { api } from "../api/endpoints";
import { useAuth } from "../auth";
import { StatusBadge } from "../components/StatusBadge";
import { DemoMarker } from "../components/DemoMarker";
import { Pagination } from "../components/Pagination";
import { OPERATION_LABELS, fmtDate } from "../lib/format";
import { POLL_MS } from "../lib/polling";

export function MyTasksPage() {
  const { user } = useAuth();
  const [sp, setSp] = useSearchParams();
  const actionRequired = sp.get("actionRequired") === "true";
  const [page, setPage] = useState(0);
  const q = useQuery({
    queryKey: ["tasks", "mine", { actionRequired, page }],
    queryFn: () => api.listTasks({ actionRequired: actionRequired || undefined, page, size: 20 }),
    refetchInterval: POLL_MS,
    placeholderData: keepPreviousData,
  });
  return (
    <div>
      <h1>Мои задания</h1>
      <label className="check">
        <input
          type="checkbox"
          checked={actionRequired}
          onChange={(e) => {
            setPage(0);
            setSp(e.target.checked ? { actionRequired: "true" } : {});
          }}
        />
        Нужно моё действие
      </label>
      {q.isError && <p className="error">Не удалось загрузить список.</p>}
      <table className="table">
        <thead>
          <tr>
            <th>Создано</th>
            <th>Операция</th>
            <th>Ссылка</th>
            <th>Статус</th>
          </tr>
        </thead>
        <tbody>
          {q.data?.items.map((t) => (
            <tr key={t.id}>
              <td>{fmtDate(t.createdAt)}</td>
              <td>{OPERATION_LABELS[t.operationType]}</td>
              <td>
                <Link to={`/tasks/${t.id}`}>{t.reference}</Link> <DemoMarker task={t} compact />
              </td>
              <td>
                <StatusBadge status={t.userStatus} />
              </td>
            </tr>
          ))}
          {q.data && q.data.items.length === 0 && (
            <tr>
              <td colSpan={4} className="muted">
                {user?.systemNotice ? (
                  <span className="error" role="alert" data-testid="system-notice">
                    Список пуст не потому, что заданий нет: демонстрационные данные не загрузились. {user.systemNotice}
                  </span>
                ) : (
                  "Заданий нет"
                )}
              </td>
            </tr>
          )}
        </tbody>
      </table>
      {q.data && (
        <Pagination page={q.data.page} totalPages={q.data.totalPages} totalElements={q.data.totalElements} totalExact={q.data.totalExact} onPage={setPage} />
      )}
    </div>
  );
}

import { useState } from "react";
import { Link } from "react-router-dom";
import { useQuery } from "@tanstack/react-query";
import { api } from "../api/endpoints";
import { OPERATION_LABELS, fmtDate } from "../lib/format";
import type { OperationType } from "../api/types";

function isoDay(d: Date): string {
  return d.toISOString().slice(0, 10);
}

export function ReportPage() {
  const today = new Date();
  const [from, setFrom] = useState(isoDay(new Date(today.getTime() - 7 * 86400000)));
  const [to, setTo] = useState(isoDay(today));
  const fromIso = new Date(`${from}T00:00:00`).toISOString();
  // period is half-open [from, to): include the whole last day
  const toIso = new Date(new Date(`${to}T00:00:00`).getTime() + 86400000).toISOString();
  const q = useQuery({ queryKey: ["report", fromIso, toIso], queryFn: () => api.completionReport(fromIso, toIso) });
  const r = q.data;
  return (
    <div>
      <h1>Отчёт о выполнении</h1>
      <div className="filters">
        <label className="field">
          <span>С</span>
          <input type="date" value={from} onChange={(e) => setFrom(e.target.value)} />
        </label>
        <label className="field">
          <span>По (включительно)</span>
          <input type="date" value={to} onChange={(e) => setTo(e.target.value)} />
        </label>
      </div>
      {q.isError && <p className="error">Не удалось загрузить отчёт.</p>}
      {r && (
        <>
          <div className="tiles">
            <div className="tile tile-success">
              <div className="tile-n">{r.completedTotal}</div>
              Выполнено (результат получен)
            </div>
            {Object.entries(r.byOperationType).map(([k, v]) => (
              <div className="tile" key={k}>
                <div className="tile-n">{v}</div>
                {OPERATION_LABELS[k as OperationType] ?? k}
              </div>
            ))}
          </div>
          <h2>Не входит в «выполнено»</h2>
          <div className="tiles">
            <div className="tile tile-warning">
              <div className="tile-n">{r.closedManuallyUnconfirmed}</div>
              Закрыто вручную без подтверждения
            </div>
            <div className="tile tile-warning">
              <div className="tile-n">{r.closedManuallyAwaitingResolution ?? 0}</div>
              Закрыто вручную, ожидает разбора (внешне исполнено)
            </div>
          </div>
          {r.itemsTruncated && <p className="banner banner-warning">Показаны 500 последних заданий; итоги выше полные.</p>}
          <table className="table">
            <thead>
              <tr>
                <th>Выполнено</th>
                <th>Операция</th>
                <th>Ссылка</th>
                <th>Инициатор</th>
                <th>Код результата</th>
              </tr>
            </thead>
            <tbody>
              {r.items.map((i) => (
                <tr key={i.taskId}>
                  <td>{fmtDate(i.completedAt)}</td>
                  <td>{OPERATION_LABELS[i.operationType]}</td>
                  <td>
                    <Link to={`/operator/tasks/${i.taskId}`}>{i.reference}</Link>
                    {i.confirmedAfterManualClose && <span className="chip">подтверждено после ручного закрытия</span>}
                  </td>
                  <td>{i.initiator ?? "—"}</td>
                  <td>{i.resultCode ?? "—"}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </>
      )}
    </div>
  );
}

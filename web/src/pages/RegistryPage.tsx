import { useState } from "react";
import { Link } from "react-router-dom";
import { keepPreviousData, useQuery } from "@tanstack/react-query";
import { api } from "../api/endpoints";
import type { OperationType, TaskListParams, TaskState } from "../api/types";
import { Pagination } from "../components/Pagination";
import { DemoMarker } from "../components/DemoMarker";
import { OPERATION_LABELS, STATE_LABELS, fmtDate } from "../lib/format";
import { POLL_MS } from "../lib/polling";

type Filters = {
  state: TaskState | "";
  operationType: OperationType | "";
  initiator: string;
  q: string;
  from: string;
  to: string;
  attention: boolean;
  discrepancy: boolean;
  sort: NonNullable<TaskListParams["sort"]>;
};

const EMPTY: Filters = { state: "", operationType: "", initiator: "", q: "", from: "", to: "", attention: false, discrepancy: false, sort: "createdAt,desc" };

function dayStart(d: string): string | undefined {
  return d ? new Date(`${d}T00:00:00`).toISOString() : undefined;
}
function dayEnd(d: string): string | undefined {
  return d ? new Date(`${d}T23:59:59.999`).toISOString() : undefined;
}

/** Server-side paging and filtering only (H21): the browser never loads the whole registry. */
export function RegistryPage() {
  const [draft, setDraft] = useState<Filters>(EMPTY);
  const [applied, setApplied] = useState<Filters>(EMPTY);
  const [page, setPage] = useState(0);
  const params: TaskListParams = {
    page,
    size: 20,
    state: applied.state ? [applied.state] : undefined,
    operationType: applied.operationType || undefined,
    initiator: applied.initiator || undefined,
    q: applied.q || undefined,
    createdFrom: dayStart(applied.from),
    createdTo: dayEnd(applied.to),
    attentionRequired: applied.attention || undefined,
    discrepancy: applied.discrepancy || undefined,
    sort: applied.sort,
  };
  const q = useQuery({
    queryKey: ["tasks", "registry", params],
    queryFn: () => api.listTasks(params),
    refetchInterval: POLL_MS,
    placeholderData: keepPreviousData,
  });
  const set = <K extends keyof Filters>(k: K, v: Filters[K]) => setDraft((d) => ({ ...d, [k]: v }));
  return (
    <div>
      <h1>Реестр заданий</h1>
      <form
        className="filters"
        onSubmit={(e) => {
          e.preventDefault();
          setPage(0);
          setApplied(draft);
        }}
      >
        <label className="field">
          <span>Состояние</span>
          <select value={draft.state} onChange={(e) => set("state", e.target.value as TaskState | "")}>
            <option value="">Любое</option>
            {(Object.keys(STATE_LABELS) as TaskState[]).map((s) => (
              <option key={s} value={s}>
                {STATE_LABELS[s]}
              </option>
            ))}
          </select>
        </label>
        <label className="field">
          <span>Тип</span>
          <select value={draft.operationType} onChange={(e) => set("operationType", e.target.value as OperationType | "")}>
            <option value="">Любой</option>
            {(Object.keys(OPERATION_LABELS) as OperationType[]).map((s) => (
              <option key={s} value={s}>
                {OPERATION_LABELS[s]}
              </option>
            ))}
          </select>
        </label>
        <label className="field">
          <span>Инициатор</span>
          <input value={draft.initiator} onChange={(e) => set("initiator", e.target.value)} />
        </label>
        <label className="field">
          <span>Поиск по ссылке</span>
          <input value={draft.q} maxLength={64} onChange={(e) => set("q", e.target.value)} />
        </label>
        <label className="field">
          <span>Создано с</span>
          <input type="date" value={draft.from} onChange={(e) => set("from", e.target.value)} />
        </label>
        <label className="field">
          <span>по</span>
          <input type="date" value={draft.to} onChange={(e) => set("to", e.target.value)} />
        </label>
        <label className="check">
          <input type="checkbox" checked={draft.attention} onChange={(e) => set("attention", e.target.checked)} />
          Требует внимания
        </label>
        <label className="check">
          <input type="checkbox" checked={draft.discrepancy} onChange={(e) => set("discrepancy", e.target.checked)} />
          Расхождение
        </label>
        <label className="field">
          <span>Порядок</span>
          <select value={draft.sort} onChange={(e) => set("sort", e.target.value as Filters["sort"])}>
            <option value="createdAt,desc">Сначала новые</option>
            <option value="createdAt,asc">Сначала старые</option>
            <option value="updatedAt,desc">По изменению</option>
          </select>
        </label>
        <button type="submit" className="primary">
          Применить
        </button>
        <button
          type="button"
          onClick={() => {
            setDraft(EMPTY);
            setApplied(EMPTY);
            setPage(0);
          }}
        >
          Сбросить
        </button>
      </form>
      {q.isError && <p className="error">Не удалось загрузить реестр.</p>}
      <table className="table">
        <thead>
          <tr>
            <th>Создано</th>
            <th>Инициатор</th>
            <th>Операция</th>
            <th>Ссылка</th>
            <th>Состояние</th>
            <th>Флаги</th>
          </tr>
        </thead>
        <tbody>
          {q.data?.items.map((t) => (
            <tr key={t.id}>
              <td>{fmtDate(t.createdAt)}</td>
              <td>{t.initiator}</td>
              <td>{OPERATION_LABELS[t.operationType]}</td>
              <td>
                <Link to={`/operator/tasks/${t.id}`}>{t.reference}</Link> <DemoMarker task={t} compact />
              </td>
              <td>
                <span className={`badge badge-${t.userStatus.tone}`} title={t.state}>
                  {STATE_LABELS[t.state]}
                </span>
              </td>
              <td>
                {t.attentionRequired && <span className="chip chip-warn">внимание</span>}
                {t.discrepancy && <span className="chip chip-warn">расхождение</span>}
              </td>
            </tr>
          ))}
          {q.data && q.data.items.length === 0 && (
            <tr>
              <td colSpan={6} className="muted">
                Ничего не найдено
              </td>
            </tr>
          )}
        </tbody>
      </table>
      {q.data && <Pagination page={q.data.page} totalPages={q.data.totalPages} totalElements={q.data.totalElements} totalExact={q.data.totalExact} onPage={setPage} />}
    </div>
  );
}

import { useState } from "react";
import { keepPreviousData, useQuery, useQueryClient } from "@tanstack/react-query";
import { api } from "../api/endpoints";
import type { QuarantineItem } from "../api/types";
import { ActionDialog } from "../components/ActionDialog";
import { Pagination } from "../components/Pagination";
import { Coded } from "../components/Coded";
import { DECISION_LABELS, QUARANTINE_REASONS, fmtDate, labelOf } from "../lib/format";
import { POLL_MS } from "../lib/polling";

type Dlg = { kind: "resolve" | "reprocess"; item: QuarantineItem };

export function QuarantinePage() {
  const qc = useQueryClient();
  const [page, setPage] = useState(0);
  const [resolved, setResolved] = useState(false);
  const [dlg, setDlg] = useState<Dlg | null>(null);
  const [note, setNote] = useState<string | null>(null);
  const q = useQuery({
    queryKey: ["quarantine", page, resolved],
    queryFn: () => api.listQuarantine({ page, size: 20, resolved }),
    refetchInterval: POLL_MS,
    placeholderData: keepPreviousData,
  });
  const refresh = () => {
    void qc.invalidateQueries({ queryKey: ["quarantine"] });
    void qc.invalidateQueries({ queryKey: ["counter"] });
    void qc.invalidateQueries({ queryKey: ["queue"] });
  };
  return (
    <div>
      <h1>Карантин</h1>
      <p className="muted">Входящие сообщения, которые не удалось применить. Сырое тело сохранено как пришло.</p>
      <label className="check">
        <input
          type="checkbox"
          checked={resolved}
          onChange={(e) => {
            setPage(0);
            setResolved(e.target.checked);
          }}
        />
        Показать разобранные
      </label>
      {note && <p className="banner banner-info">{note}</p>}
      {q.data?.items.map((i) => (
        <div className="card" key={i.id} data-testid="quarantine-item">
          <div className="inbound-head">
            <span>{fmtDate(i.receivedAt)}</span>
            <span className="chip chip-warn"><Coded dict={QUARANTINE_REASONS} code={i.reason} /></span>
            <code>{i.id}</code>
          </div>
          {i.detail && <p>{i.detail}</p>}
          <pre className="raw">{i.rawBody}</pre>
          {i.resolved ? (
            <p className="muted">
              Разобрано: {i.resolvedBy}, {fmtDate(i.resolvedAt)} — {i.resolutionComment}
            </p>
          ) : (
            <div className="actions">
              {i.reason === "PROCESSING_FAILED" && (
                <button type="button" className="primary" onClick={() => setDlg({ kind: "reprocess", item: i })}>
                  Обработать повторно
                </button>
              )}
              <button type="button" onClick={() => setDlg({ kind: "resolve", item: i })}>
                Разобрано
              </button>
            </div>
          )}
        </div>
      ))}
      {q.data && q.data.items.length === 0 && <p className="muted">Карантин пуст</p>}
      {q.data && (
        <Pagination page={q.data.page} totalPages={Math.ceil(q.data.totalElements / q.data.size)} totalElements={q.data.totalElements} onPage={setPage} />
      )}
      {dlg?.kind === "resolve" && (
        <ActionDialog
          title="Разобрано"
          confirmLabel="Отметить разобранным"
          onConfirm={async (c) => {
            await api.resolveQuarantine(dlg.item.id, c);
            refresh();
          }}
          onClose={() => setDlg(null)}
          onStale={refresh}
        >
          <p>Сообщение не будет применено. Комментарий попадёт в аудит.</p>
        </ActionDialog>
      )}
      {dlg?.kind === "reprocess" && (
        <ActionDialog
          title="Обработать повторно"
          confirmLabel="Обработать"
          onConfirm={async (c) => {
            const r = await api.reprocessQuarantine(dlg.item.id, c);
            setNote(`Результат повторной обработки: ${labelOf(DECISION_LABELS, r.status)}`);
            refresh();
          }}
          onClose={() => setDlg(null)}
          onStale={refresh}
        >
          <p>Сохранённое сообщение пройдёт обработку заново, как будто только что пришло. Запись пойдёт в аудит.</p>
        </ActionDialog>
      )}
    </div>
  );
}

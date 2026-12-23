import { useState } from "react";
import { Link, useParams } from "react-router-dom";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { api } from "../api/endpoints";
import { ApiError } from "../api/client";
import type { InboundMessage, TaskDetails } from "../api/types";
import { StatusBadge } from "../components/StatusBadge";
import { DemoMarker } from "../components/DemoMarker";
import { DemoBlock } from "../components/DemoBlock";
import { useDemoEnabled } from "../components/Layout";
import { ActionDialog } from "../components/ActionDialog";
import { Coded, Transition } from "../components/Coded";
import {
  ATTEMPT_KIND_LABELS,
  ATTEMPT_OUTCOME_LABELS,
  AUDIT_ACTION_LABELS,
  DECISION_LABELS,
  MESSAGE_KIND_LABELS,
  MESSAGE_OUTCOME_LABELS,
  OPERATION_LABELS,
  STATE_LABELS,
  TRIGGER_LABELS,
  fmtDate,
  labelOf,
} from "../lib/format";
import { POLL_MS } from "../lib/polling";

export const CLOSE_TEXT =
  "Это не \"Считать выполненным\": задание не попадёт в отчёт о выполнении, инициатор увидит \"Закрыто оператором, не подтверждено\". Мы продолжим спрашивать у внешней системы статус; если придёт реальный результат, он будет записан и задание отметится для разбора.";

type Dlg = "RETRY" | "CLOSE_MANUALLY" | "ACCEPT_EXTERNAL_RESULT" | "KEEP_CLOSED" | "ACKNOWLEDGE_DISCREPANCY" | "ACKNOWLEDGE_REJECTION";

const BUTTONS: Record<Dlg, string> = {
  RETRY: "Повторить сейчас",
  CLOSE_MANUALLY: "Закрыть вручную",
  ACCEPT_EXTERNAL_RESULT: "Принять внешний результат",
  KEEP_CLOSED: "Оставить закрытым",
  ACKNOWLEDGE_DISCREPANCY: "Расхождение разобрано",
  ACKNOWLEDGE_REJECTION: "Отказ разобран",
};

export function InboundRow({ m }: { m: InboundMessage }) {
  const notApplied = m.decision !== "APPLIED";
  return (
    <div className={`inbound ${notApplied ? "inbound-skipped" : ""}`} data-testid="inbound-message">
      <div className="inbound-head">
        <span>{fmtDate(m.receivedAt)}</span>
        <span>sequence: {m.sequence ?? "—"}</span>
        <span>messageId: {m.messageId ?? "—"}</span>
        <span title={`${m.kind ?? ""} ${m.outcome ?? ""}`.trim()}>
          {labelOf(MESSAGE_KIND_LABELS, m.kind)} {labelOf(MESSAGE_OUTCOME_LABELS, m.outcome)}
        </span>
        <span className={`chip ${notApplied ? "chip-warn" : "chip-ok"}`}>{DECISION_LABELS[m.decision] ?? m.decision}</span>
      </div>
      {notApplied && (
        <p className="decision-note" data-testid="decision-note">
          <strong>Почему не применено:</strong> {m.decisionNote ?? DECISION_LABELS[m.decision]}
        </p>
      )}
      {!notApplied && m.decisionNote && (
        <p className="decision-note" data-testid="decision-note">
          <strong>Примечание:</strong> {m.decisionNote}
        </p>
      )}
      <pre className="raw">{m.rawBody}</pre>
    </div>
  );
}

export function OperatorCardPage() {
  const { taskId = "" } = useParams();
  const qc = useQueryClient();
  // version of the task at the moment the dialog was opened: the optimistic lock must use it, not a later poll
  const [dlg, setDlg] = useState<{ kind: Dlg; version: number } | null>(null);
  const [note, setNote] = useState<string | null>(null);
  const demoEnabled = useDemoEnabled();
  const q = useQuery({
    queryKey: ["operator", "task", taskId],
    queryFn: () => api.getDetails(taskId),
    refetchInterval: POLL_MS,
    retry: false,
  });
  const refetch = () => {
    void qc.invalidateQueries({ queryKey: ["operator"] });
    void qc.invalidateQueries({ queryKey: ["queue"] });
    void qc.invalidateQueries({ queryKey: ["counter"] });
  };

  if (q.isError) {
    const nf = q.error instanceof ApiError && q.error.status === 404;
    return (
      <div className="card">
        <h1>{nf ? "Задание не найдено" : "Не удалось загрузить задание"}</h1>
      </div>
    );
  }
  const d: TaskDetails | undefined = q.data;
  if (!d) return <p className="muted">Загрузка…</p>;
  const t = d.task;
  const allowed = new Set(d.allowedActions ?? []);

  async function run(kind: Dlg, comment: string, v: number) {
    switch (kind) {
      case "RETRY":
        await api.retryTask(taskId, v, comment);
        setNote("Попытка запланирована: её исход появится в истории попыток.");
        break;
      case "CLOSE_MANUALLY":
        await api.closeManually(taskId, v, comment);
        break;
      case "ACCEPT_EXTERNAL_RESULT":
      case "KEEP_CLOSED": {
        await api.resolveDiscrepancy(taskId, v, kind, comment);
        break;
      }
      case "ACKNOWLEDGE_DISCREPANCY":
        await api.resolveDiscrepancy(taskId, v, "ACKNOWLEDGE", comment);
        break;
      case "ACKNOWLEDGE_REJECTION":
        await api.acknowledgeRejectionByOperator(taskId, v, comment);
        break;
    }
    refetch();
  }

  return (
    <div>
      <p>
        <Link to="/operator/queue">← Очередь проблем</Link>
      </p>
      <div className="card">
        <h1>
          {OPERATION_LABELS[t.operationType]} · {t.reference}
        </h1>
        <DemoMarker task={t} />
        {t.demoScenario && demoEnabled && <DemoBlock taskId={t.id} scenario={t.demoScenario} />}
        <div className="status-line">
          <span className="label-pair" data-testid="state-pair">
            <span className="label">Состояние:</span>
            <span className="chip" data-testid="state-chip">
              <Coded dict={STATE_LABELS} code={t.state} />
            </span>
          </span>
          <span className="label-pair" data-testid="initiator-sees">
            <span className="label">Инициатор видит:</span>
            <StatusBadge status={t.userStatus} />
          </span>
          {t.attentionRequired && <span className="chip chip-warn">требует внимания</span>}
          {t.discrepancy && <span className="chip chip-warn">расхождение</span>}
        </div>
        <dl className="kv">
          <dt>Постоянный ключ операции (operationKey)</dt>
          <dd>
            <code data-testid="operation-key">{d.operationKey}</code>
            <div className="muted">один на всё задание; по нему внешняя система исполняет операцию один раз</div>
          </dd>
          <dt>Инициатор</dt>
          <dd>{t.initiator}</dd>
          <dt>Сумма / комментарий</dt>
          <dd>
            {t.amount ?? "—"} / {t.comment ?? "—"}
          </dd>
          <dt>Версия</dt>
          <dd>{t.version}</dd>
          <dt>Последний sequence</dt>
          <dd>{d.lastSequence ?? "—"}</dd>
          <dt>Следующая попытка</dt>
          <dd>{fmtDate(d.nextAttemptAt)}</dd>
          <dt>Результат</dt>
          <dd>
            {t.resultCode ?? "—"} {t.resultMessage ?? ""}
          </dd>
          {d.closeReason && (
            <>
              <dt>Причина ручного закрытия</dt>
              <dd>{d.closeReason}</dd>
            </>
          )}
          {d.externalVerdict && (
            <>
              <dt>Что говорит внешняя система</dt>
              <dd>{d.externalVerdict}</dd>
            </>
          )}
        </dl>
        {d.externalResult && (
          <p className="banner banner-warning">
            После ручного закрытия получен результат <strong>{labelOf(MESSAGE_OUTCOME_LABELS, d.externalResult.outcome)}</strong>
            {d.externalResult.resultCode ? ` (${d.externalResult.resultCode})` : ""} от {fmtDate(d.externalResult.receivedAt)}.
            Задание ждёт разбора.
          </p>
        )}

        <div className="actions">
          {(Object.keys(BUTTONS) as Dlg[])
            .filter((k) => allowed.has(k))
            .map((k) => (
              <button key={k} type="button" className={k === "CLOSE_MANUALLY" ? "danger" : "primary"} onClick={() => setDlg({ kind: k, version: t.version })}>
                {BUTTONS[k]}
              </button>
            ))}
          {allowed.size === 0 && <span className="muted">Нет доступных действий</span>}
        </div>
        {note && <p className="banner banner-info">{note}</p>}
      </div>

      <div className="card">
        <h2>Попытки ({d.attempts.length})</h2>
        <table className="table table-small">
          <thead>
            <tr>
              <th>id попытки (attemptId)</th>
              <th>Вид</th>
              <th>Триггер</th>
              <th>Начало</th>
              <th>HTTP</th>
              <th>Исход</th>
              <th>мс</th>
              <th>Следующая</th>
            </tr>
          </thead>
          <tbody>
            {d.attempts.map((a) => (
              <tr key={a.attemptId} data-testid="attempt-row">
                <td>
                  <code>{a.attemptId}</code>
                </td>
                <td>
                  <Coded dict={ATTEMPT_KIND_LABELS} code={a.kind} />
                </td>
                <td>
                  <Coded dict={TRIGGER_LABELS} code={a.trigger} />
                </td>
                <td>{fmtDate(a.startedAt)}</td>
                <td>{a.httpStatus ?? "—"}</td>
                <td>
                  <span data-testid="attempt-outcome">
                    <Coded dict={ATTEMPT_OUTCOME_LABELS} code={a.outcome} />
                  </span>
                  {a.errorClass ? <small className="code-small"> · {a.errorClass}</small> : ""}
                  {a.errorDetail ? <div className="muted">{a.errorDetail}</div> : null}
                </td>
                <td>{a.durationMs ?? "—"}</td>
                <td>{fmtDate(a.nextAttemptAt)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>

      <div className="card">
        <h2>Входящие сообщения ({d.inboundMessages.length})</h2>
        {d.inboundMessages.length === 0 && <p className="muted">Входящих сообщений нет</p>}
        {d.inboundMessages.map((m) => (
          <InboundRow key={m.id} m={m} />
        ))}
      </div>

      <div className="card">
        <h2>Аудит</h2>
        <table className="table table-small">
          <thead>
            <tr>
              <th>Время</th>
              <th>Кто</th>
              <th>Действие</th>
              <th>Переход</th>
              <th>Причина</th>
            </tr>
          </thead>
          <tbody>
            {d.audit.map((a) => (
              <tr key={a.id}>
                <td>{fmtDate(a.at)}</td>
                <td>{a.actor}</td>
                <td data-testid="audit-action">
                  <Coded dict={AUDIT_ACTION_LABELS} code={a.action} />
                </td>
                <td>
                  <Transition from={a.fromState} to={a.toState} states={STATE_LABELS} />
                </td>
                <td>{a.reason ?? ""}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>

      {dlg?.kind === "CLOSE_MANUALLY" && (
        <ActionDialog
          title="Закрыть вручную"
          commentLabel="Причина"
          confirmLabel="Закрыть вручную"
          danger
          onConfirm={(c) => run("CLOSE_MANUALLY", c, dlg.version)}
          onClose={() => setDlg(null)}
          onStale={refetch}
        >
          <p data-testid="close-text">{CLOSE_TEXT}</p>
        </ActionDialog>
      )}
      {dlg?.kind === "RETRY" && (
        <ActionDialog
          title="Повторить сейчас"
          commentLabel="Комментарий (необязательно)"
          minLength={0}
          confirmLabel="Повторить"
          onConfirm={(c) => run("RETRY", c, dlg.version)}
          onClose={() => setDlg(null)}
          onStale={refetch}
        >
          <p>Для принятого задания это запрос статуса, а не повторная отправка.</p>
        </ActionDialog>
      )}
      {dlg && dlg.kind !== "CLOSE_MANUALLY" && dlg.kind !== "RETRY" && (
        <ActionDialog
          title={BUTTONS[dlg.kind]}
          confirmLabel={BUTTONS[dlg.kind]}
          onConfirm={(c) => run(dlg.kind, c, dlg.version)}
          onClose={() => setDlg(null)}
          onStale={refetch}
        >
          {dlg.kind === "KEEP_CLOSED" && <p>Оставить закрытым можно, только если полученный результат — отказ.</p>}
          {dlg.kind === "ACCEPT_EXTERNAL_RESULT" && <p>Задание перейдёт в состояние по полученному внешнему результату.</p>}
        </ActionDialog>
      )}
    </div>
  );
}

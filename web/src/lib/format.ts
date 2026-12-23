import type { OperationType, ProblemKind, TaskState } from "../api/types";

export function fmtDate(iso?: string | null): string {
  if (!iso) return "—";
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return iso;
  return d.toLocaleString("ru-RU");
}

export function fmtTime(iso?: string | null): string {
  if (!iso) return "—";
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return iso;
  return d.toLocaleTimeString("ru-RU", { hour: "2-digit", minute: "2-digit" });
}

export function fmtAge(iso: string, now: number = Date.now()): string {
  const min = Math.max(0, Math.floor((now - new Date(iso).getTime()) / 60000));
  if (min < 1) return "меньше минуты";
  if (min < 60) return `${min} мин`;
  const h = Math.floor(min / 60);
  if (h < 48) return `${h} ч`;
  return `${Math.floor(h / 24)} дн`;
}

export const OPERATION_LABELS: Record<OperationType, string> = {
  ISSUE_CERTIFICATE: "Выдача справки",
  UPDATE_ADDRESS: "Изменение адреса",
  CLOSE_CONTRACT: "Закрытие договора",
};

export const STATE_LABELS: Record<TaskState, string> = {
  PENDING_DISPATCH: "Ожидает отправки",
  OUTCOME_UNKNOWN: "Исход неизвестен",
  ACCEPTED: "Принято внешней системой",
  COMPLETED: "Выполнено",
  REJECTED: "Отклонено",
  CLOSED_MANUALLY: "Закрыто вручную",
};

export const PROBLEM_LABELS: Record<ProblemKind, string> = {
  ATTENTION_REQUIRED: "Требует внимания",
  OUTCOME_UNKNOWN: "Исход неизвестен",
  REJECTED: "Отказ не разобран",
  DISCREPANCY: "Расхождение",
  RESULT_OVERDUE: "Результат задерживается",
  CLOSED_UNVERIFIED: "Закрыто без подтверждения",
};

export const DISCREPANCY_LABELS: Record<string, string> = {
  MISSING_EXTERNALLY: "Нет во внешней системе",
  RESULT_NOT_RECEIVED: "Результат не получен",
  ACCEPTANCE_NOT_RECORDED: "Принятие не записано",
  CLOSED_BUT_EXECUTED: "Закрыто, но исполнено",
  OUTCOME_MISMATCH: "Исходы не совпадают",
  MULTIPLE_EXECUTIONS: "Несколько исполнений",
};

export const RECON_ACTION_LABELS: Record<string, string> = {
  APPLY_EXTERNAL_STATE: "Применить внешнее состояние",
  RETRY_SEND: "Отправить заново",
  OPEN_DISCREPANCY_RESOLUTION: "Перейти к разбору",
  ACKNOWLEDGE: "Расхождение разобрано",
};

export const DECISION_LABELS: Record<string, string> = {
  APPLIED: "применено",
  DUPLICATE: "не применено: дубль",
  STALE: "не применено: устарело",
  IGNORED_FINAL: "не применено: задание уже завершено",
  RECORDED_DISCREPANCY: "записано расхождение",
  QUARANTINED: "в карантине",
  RECEIVED: "принято в обработку",
};

export const EXTERNAL_STATE_LABELS: Record<string, string> = {
  RECEIVED: "получено",
  COMPLETED: "выполнено",
  FAILED: "отказ",
};

export const QUARANTINE_REASONS: Record<string, string> = {
  UNPARSEABLE: "не разобрать",
  UNKNOWN_OPERATION: "неизвестная операция",
  SCHEMA_VIOLATION: "нарушена схема",
  PAYLOAD_TOO_LARGE: "слишком большое",
  PROCESSING_FAILED: "ошибка обработки",
};

export const STALE_TEXT = "Задание уже изменилось: обновите карточку и повторите действие";

export const ATTEMPT_KIND_LABELS: Record<string, string> = {
  SUBMIT: "Отправка",
  STATUS_CHECK: "Запрос статуса",
};

export const TRIGGER_LABELS: Record<string, string> = {
  AUTO: "автоматически",
  MANUAL: "вручную",
  LEASE_EXPIRED: "истекла аренда",
  RESULT_TIMEOUT: "результат не пришёл вовремя",
  RECONCILIATION: "сверка",
};

export const ATTEMPT_OUTCOME_LABELS: Record<string, string> = {
  IN_FLIGHT: "в процессе — ответ ещё не получен",
  ACCEPTED: "принято внешней системой",
  DUPLICATE_ACCEPTED: "принято (повтор той же операции)",
  TRANSIENT_ERROR: "временная ошибка",
  OUTCOME_UNKNOWN: "исход неизвестен",
  PERMANENT_ERROR: "окончательная ошибка",
  FOUND: "операция найдена во внешней системе",
  RESULT_FOUND: "найден результат во внешней системе",
  NOT_FOUND: "операция не найдена во внешней системе",
  STATUS_ERROR: "ошибка запроса статуса",
  DISCARDED_TASK_FINAL: "закрыта: задание уже завершено",
  LEASE_EXPIRED: "аренда истекла",
  LEASE_LOST: "аренда перехвачена другим обработчиком",
};

export const MESSAGE_KIND_LABELS: Record<string, string> = {
  PROGRESS: "прогресс",
  RESULT: "результат",
};

export const MESSAGE_OUTCOME_LABELS: Record<string, string> = {
  SUCCEEDED: "успех",
  FAILED: "отказ",
};

export const AUDIT_ACTION_LABELS: Record<string, string> = {
  CREATED: "Задание создано",
  SUBMIT_ACCEPTED: "Отправка принята",
  OUTCOME_BECAME_UNKNOWN: "Исход стал неизвестен",
  STATUS_NOT_FOUND_RESUBMIT: "Не найдено, отправка заново",
  ACCEPTANCE_CONFIRMED: "Принятие подтверждено",
  SUBMIT_REJECTED: "Отправка отклонена",
  RESULT_SUCCEEDED: "Получен успешный результат",
  RESULT_FAILED: "Получен отказ",
  PROGRESS_ACCEPTED: "Получено подтверждение принятия",
  PROGRESS_REPEATED: "Повтор подтверждения принятия",
  RESULT_AFTER_CLOSE: "Результат после ручного закрытия",
  PROGRESS_AFTER_CLOSE: "Прогресс после ручного закрытия",
  MANUAL_RETRY: "Ручной повтор",
  CLOSED_BY_OPERATOR: "Закрыто оператором",
  CLOSED_MANUALLY: "Закрыто вручную",
  EXTERNAL_RESULT_ACCEPTED: "Внешний результат принят",
  KEPT_CLOSED: "Оставлено закрытым",
  EXTERNAL_FORGOT_OPERATION: "Внешняя система забыла операцию",
  CLOSE_CONFIRMED_NOT_FOUND: "Закрытие подтверждено: операции нет",
  REJECTION_ACKNOWLEDGED_BY_INITIATOR: "Отказ принят инициатором",
  REJECTION_ACKNOWLEDGED_BY_OPERATOR: "Отказ разобран оператором",
  DISCREPANCY_RESOLVED: "Расхождение разобрано",
  RESULT_CONFLICTS_WITH_FINAL: "Результат противоречит итогу",
  DISCREPANCY_FLAGGED: "Отмечено расхождение",
  ATTENTION_RAISED: "Требует внимания",
  SEQUENCE_RECORDED: "Запомнен номер сообщения",
  MESSAGE_STALE: "Устаревшее сообщение",
  RECONCILIATION_RUN: "Запуск сверки",
  RECONCILIATION_ACTION: "Действие по сверке",
  RECONCILIATION_STALE: "Сверка: задание изменилось",
  QUARANTINE_REPROCESSED: "Карантин: повторная обработка",
  QUARANTINE_RESOLVED: "Карантин: разобрано",
  QUARANTINED: "Помещено в карантин",
  DEMO_SCENARIO_RUN: "Запуск демо-сценария",
  DEMO_FAULTS_SET: "Демо: включены сбои",
  DEMO_FAULTS_RESET: "Демо: сбои сброшены",
  DEMO_FORGET: "Демо: операция забыта",
  DEMO_INJECT_GARBAGE: "Демо: подброшено мусорное сообщение",
  LOGIN: "Вход",
  LOGIN_FAILED: "Неудачный вход",
  LOGOUT: "Выход",
  RETRY: "Повтор",
  CLOSE_MANUALLY: "Закрыть вручную",
  ACKNOWLEDGE: "Разобрано",
};

/** Russian name for a code; unknown codes fall back to the code itself. */
export function labelOf(dict: Record<string, string>, code: string | null | undefined): string {
  if (!code) return "";
  return dict[code] ?? code;
}

/** «Принято внешней системой (ACCEPTED)» as plain text, for titles and option labels. */
export function fmtTransition(from?: string | null, to?: string | null): string {
  const f = from ? labelOf(STATE_LABELS, from) : "";
  const t = to ? labelOf(STATE_LABELS, to) : "";
  return f || t ? `${f} → ${t}` : "";
}

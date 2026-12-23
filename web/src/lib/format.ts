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
};

export const QUARANTINE_REASONS: Record<string, string> = {
  UNPARSEABLE: "не разобрать",
  UNKNOWN_OPERATION: "неизвестная операция",
  SCHEMA_VIOLATION: "нарушена схема",
  PAYLOAD_TOO_LARGE: "слишком большое",
  PROCESSING_FAILED: "ошибка обработки",
};

export const STALE_TEXT = "Задание уже изменилось: обновите карточку и повторите действие";

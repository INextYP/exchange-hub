import { ApiError } from "../api/client";
import { STALE_TEXT } from "./format";

/** Human message for an action failure; 409 means the task changed under the user. */
export function actionErrorText(e: unknown): string {
  if (e instanceof ApiError) {
    if (e.status === 409) {
      if (e.code === "ATTEMPT_IN_FLIGHT") return "Попытка уже идёт: дождитесь её исхода и обновите карточку";
      if (e.code === "RECONCILIATION_RUNNING") return "Сверка уже идёт — дождитесь её завершения, страница обновится сама";
      if (e.code === "DEMO_SEED_RUNNING") return "Демонстрационные данные ещё загружаются. Повторите, когда загрузка закончится";
      if (e.code === "ALREADY_RESOLVED") return "Уже разобрано: обновите страницу";
      return STALE_TEXT;
    }
    if (e.status === 403) return "Нет доступа к этому действию";
    return e.detail ?? e.message;
  }
  return "Не удалось связаться с сервером. Проверьте соединение и повторите.";
}

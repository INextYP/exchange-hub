import type { TaskView } from "../api/types";

const TITLES: Record<NonNullable<TaskView["demoScenario"]>, string> = {
  LOST_RESPONSE: "потеря ответа после исполнения",
  UNAVAILABLE: "внешняя система недоступна",
  DUPLICATE_DELIVERY: "дубль доставки результата",
  DELAYED_RESULT: "результат приходит с задержкой",
  REJECTED: "отказ по содержанию",
  RESULT_AFTER_MANUAL_CLOSE: "результат после ручного закрытия",
  GARBAGE_MESSAGE: "битое сообщение",
  MISSING_EXTERNALLY: "операция пропала во внешней системе",
};

export function demoTitle(task: Pick<TaskView, "demoScenario">): string | null {
  const s = task.demoScenario;
  return s ? (TITLES[s] ?? s) : null;
}

/** H22: tasks created by a demo-scenario button are marked, so nobody takes them for the initiator's own. */
export function DemoMarker({ task, compact }: { task: Pick<TaskView, "demoScenario">; compact?: boolean }) {
  const t = demoTitle(task);
  if (!t) return null;
  return compact ? (
    <span className="chip chip-demo" data-testid="demo-marker" title={`Создано демо-сценарием: ${t}`}>
      демо
    </span>
  ) : (
    <p className="banner banner-info" data-testid="demo-marker">
      Создано демо-сценарием: {t}
    </p>
  );
}

import type { Role } from "./api/types";

export type MenuItem = { to: string; label: string; roles: Role[] };

export const MENU: MenuItem[] = [
  { to: "/tasks/new", label: "Новое задание", roles: ["INITIATOR"] },
  { to: "/tasks", label: "Мои задания", roles: ["INITIATOR"] },
  { to: "/operator/queue", label: "Очередь проблем", roles: ["OPERATOR"] },
  { to: "/operator/quarantine", label: "Карантин", roles: ["OPERATOR"] },
  { to: "/reconciliation", label: "Сверка", roles: ["OPERATOR", "SUPERVISOR"] },
  { to: "/registry", label: "Реестр", roles: ["OPERATOR", "SUPERVISOR"] },
  { to: "/reports/completion", label: "Отчёт о выполнении", roles: ["SUPERVISOR"] },
  { to: "/audit", label: "Журнал аудита", roles: ["SUPERVISOR"] },
  { to: "/demo", label: "Демо-сценарии", roles: ["OPERATOR"] },
];

export function menuFor(role: Role): MenuItem[] {
  return MENU.filter((m) => m.roles.includes(role));
}

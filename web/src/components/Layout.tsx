import { NavLink, Outlet } from "react-router-dom";
import { useQuery } from "@tanstack/react-query";
import { useAuth } from "../auth";
import { menuFor } from "../menu";
import { api } from "../api/endpoints";
import { ActionRequiredCounter, OperatorCounter } from "./Counters";
import { IntegrationBanner } from "./IntegrationBanner";

const ROLE_LABELS = { INITIATOR: "Инициатор", OPERATOR: "Оператор", SUPERVISOR: "Руководитель" } as const;

export function useDemoEnabled(): boolean {
  const { user } = useAuth();
  const q = useQuery({
    queryKey: ["demo-enabled"],
    queryFn: async () => {
      try {
        await api.demoScenarios();
        return true;
      } catch {
        return false;
      }
    },
    enabled: user?.role === "OPERATOR",
    staleTime: 60_000,
    retry: false,
  });
  return q.data === true;
}

export function Layout() {
  const { user, logout } = useAuth();
  const demo = useDemoEnabled();
  if (!user) return null;
  const items = menuFor(user.role).filter((m) => m.to !== "/demo" || demo);
  return (
    <div className="app">
      <header className="header">
        <span className="brand">Exchange Hub</span>
        <nav aria-label="Меню">
          {items.map((m) => (
            <NavLink key={m.to} to={m.to} end={m.to === "/tasks"}>
              {m.label}
            </NavLink>
          ))}
        </nav>
        <span className="spacer" />
        {user.role === "INITIATOR" && <ActionRequiredCounter />}
        {user.role === "OPERATOR" && <OperatorCounter />}
        <span className="user">
          {user.displayName} · {ROLE_LABELS[user.role]}
        </span>
        <button type="button" onClick={() => void logout()}>
          Выйти
        </button>
      </header>
      {(user.role === "OPERATOR" || user.role === "SUPERVISOR") && <IntegrationBanner />}
      <main className="content">
        <Outlet />
      </main>
    </div>
  );
}

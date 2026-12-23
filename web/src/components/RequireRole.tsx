import { Navigate, Outlet, useLocation } from "react-router-dom";
import { useAuth } from "../auth";
import type { Role } from "../api/types";

export function NoAccess() {
  return (
    <div className="card">
      <h1>Нет доступа</h1>
      <p>Этот раздел недоступен для вашей роли.</p>
    </div>
  );
}

export function RequireAuth() {
  const { user, loading } = useAuth();
  const loc = useLocation();
  if (loading) return <p className="muted pad">Загрузка…</p>;
  if (!user) return <Navigate to="/login" replace state={{ from: loc.pathname + loc.search }} />;
  return <Outlet />;
}

export function RequireRole({ roles }: { roles: Role[] }) {
  const { user } = useAuth();
  if (!user || !roles.includes(user.role)) return <NoAccess />;
  return <Outlet />;
}

import { useState, type FormEvent } from "react";
import { Navigate, useLocation, useNavigate } from "react-router-dom";
import { useAuth } from "../auth";
import { ApiError } from "../api/client";

const DEMO = ["initiator1", "initiator2", "operator1", "supervisor1"];

export function homeFor(role: string): string {
  return role === "INITIATOR" ? "/tasks" : role === "OPERATOR" ? "/operator/queue" : "/registry";
}

export function LoginPage() {
  const { user, login } = useAuth();
  const nav = useNavigate();
  const loc = useLocation();
  const [username, setUsername] = useState("");
  const [password, setPassword] = useState("");
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  if (user) return <Navigate to={homeFor(user.role)} replace />;

  async function submit(e: FormEvent) {
    e.preventDefault();
    setBusy(true);
    setError(null);
    try {
      await login(username, password);
      const from = (loc.state as { from?: string } | null)?.from;
      nav(from ?? "/", { replace: true });
    } catch (err) {
      setError(
        err instanceof ApiError && err.status === 401
          ? "Неверный логин или пароль"
          : "Не удалось войти. Попробуйте ещё раз.",
      );
    } finally {
      setBusy(false);
    }
  }

  return (
    <div className="login">
      <form className="card" onSubmit={submit}>
        <h1>Exchange Hub</h1>
        <label className="field">
          <span>Логин</span>
          <input value={username} onChange={(e) => setUsername(e.target.value)} autoFocus name="username" />
        </label>
        <label className="field">
          <span>Пароль</span>
          <input
            type="password"
            value={password}
            onChange={(e) => setPassword(e.target.value)}
            name="password"
          />
        </label>
        {error && (
          <p className="error" role="alert">
            {error}
          </p>
        )}
        <button type="submit" className="primary" disabled={busy || !username || !password}>
          Войти
        </button>
        <div className="demo-hint">
          <strong>Демо-учётки</strong> (пароль <code>demo-&lt;логин&gt;</code>):
          <ul>
            {DEMO.map((u) => (
              <li key={u}>
                <button
                  type="button"
                  className="link"
                  onClick={() => {
                    setUsername(u);
                    setPassword(`demo-${u}`);
                  }}
                >
                  {u}
                </button>
              </li>
            ))}
          </ul>
        </div>
      </form>
    </div>
  );
}

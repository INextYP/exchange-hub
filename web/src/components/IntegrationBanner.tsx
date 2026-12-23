import { useQuery } from "@tanstack/react-query";
import { api } from "../api/endpoints";
import { fmtDate } from "../lib/format";
import { POLL_MS } from "../lib/polling";
import { useAuth } from "../auth";

/** Signature rejections are an alarm only while recent; the counter itself is cumulative until restart. */
export const SIGNATURE_ALARM_WINDOW_MS = 15 * 60 * 1000;

const REASONS: Record<string, string> = {
  signature: "неверная подпись",
  window: "время сообщения вне допустимого окна",
  missing: "нет заголовков подписи",
};

/** D07: one shared integration alarm. Read-only for everyone who sees it. */
export function IntegrationBanner({ now = Date.now }: { now?: () => number } = {}) {
  const { user } = useAuth();
  const q = useQuery({
    queryKey: ["integration-status"],
    queryFn: api.getIntegrationStatus,
    refetchInterval: POLL_MS,
  });
  const s = q.data;
  if (!s) return null;
  const sig = s.inboundSignatureRejections;
  const lastAt = sig?.lastAt ? Date.parse(sig.lastAt) : NaN;
  // a rejection with no timestamp cannot be proven old, so it counts as recent
  const sigRecent = !!sig && sig.total > 0 && (Number.isNaN(lastAt) || now() - lastAt <= SIGNATURE_ALARM_WINDOW_MS);
  const sigOld = !!sig && sig.total > 0 && !sigRecent;
  if (!s.clientTokenRejected && !sigRecent && !s.demoSeedFailure) {
    // old rejections: no alarm, only a neutral line for the operator
    if (sigOld && sig && user?.role === "OPERATOR") {
      return (
        <p className="muted" data-testid="signature-history">
          С запуска приложения отклонено входящих сообщений с неверной подписью или временем: {sig.total}, последнее {fmtDate(sig.lastAt)}.
        </p>
      );
    }
    return null;
  }
  return (
    <div className="banner banner-danger" role="alert" data-testid="integration-banner">
      <strong>Состояние интеграции</strong>
      {s.demoSeedFailure && (
        <p data-testid="demo-seed-failure">Засев демо-данных не удался: {s.demoSeedFailure}</p>
      )}
      {s.clientTokenRejected && (
        <p>
          Внешняя система отклоняет наш токен (HTTP {s.lastHttpStatus ?? "?"}) с {fmtDate(s.since)}. Задания
          ({s.waitingTasks}) продолжают повторять отправку. Нужно проверить настройки токена.
        </p>
      )}
      {sigRecent && sig && (
        <p>
          Входящие сообщения с неверной подписью или временем отклонены: {sig.total}
          {sig.lastAt ? `, последнее ${fmtDate(sig.lastAt)}` : ""}
          {sig.lastReason ? ` (${REASONS[sig.lastReason] ?? sig.lastReason})` : ""}. Такие сообщения не
          сохраняются.
        </p>
      )}
    </div>
  );
}

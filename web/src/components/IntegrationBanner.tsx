import { useQuery } from "@tanstack/react-query";
import { api } from "../api/endpoints";
import { fmtDate } from "../lib/format";
import { POLL_MS } from "../lib/polling";

const REASONS: Record<string, string> = {
  signature: "неверная подпись",
  window: "время сообщения вне допустимого окна",
  missing: "нет заголовков подписи",
};

/** D07: one shared integration alarm. Read-only for everyone who sees it. */
export function IntegrationBanner() {
  const q = useQuery({
    queryKey: ["integration-status"],
    queryFn: api.getIntegrationStatus,
    refetchInterval: POLL_MS,
  });
  const s = q.data;
  if (!s) return null;
  const sig = s.inboundSignatureRejections;
  const sigRejected = !!sig && sig.total > 0;
  if (!s.clientTokenRejected && !sigRejected) return null;
  return (
    <div className="banner banner-danger" role="alert" data-testid="integration-banner">
      <strong>Состояние интеграции</strong>
      {s.clientTokenRejected && (
        <p>
          Внешняя система отклоняет наш токен (HTTP {s.lastHttpStatus ?? "?"}) с {fmtDate(s.since)}. Задания
          ({s.waitingTasks}) продолжают повторять отправку. Нужно проверить настройки токена.
        </p>
      )}
      {sigRejected && sig && (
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

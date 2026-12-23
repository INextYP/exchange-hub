import { useQuery } from "@tanstack/react-query";
import { Link } from "react-router-dom";
import { api } from "../api/endpoints";
import { POLL_MS } from "../lib/polling";

/** D01: initiator notification, visible from every screen. */
export function ActionRequiredCounter() {
  const q = useQuery({
    queryKey: ["counter", "action-required"],
    queryFn: () => api.listTasks({ actionRequired: true, size: 1 }),
    refetchInterval: POLL_MS,
  });
  const n = q.data?.totalElements ?? 0;
  // the server stops counting at a cap (totalExact false): show "1000+", never the bound as if it were the number
  const label = q.data && !q.data.totalExact ? "1000+" : String(n);
  return (
    <Link
      to="/tasks?actionRequired=true"
      className={`counter ${n > 0 ? "counter-hot" : ""}`}
      data-testid="action-counter"
    >
      Нужно ваше действие: {label}
    </Link>
  );
}

/** Operator: problem queue plus open quarantine. */
export function OperatorCounter() {
  const q = useQuery({
    queryKey: ["counter", "operator"],
    queryFn: () => api.getQueue({ page: 0, size: 1 }),
    refetchInterval: POLL_MS,
  });
  const queue = q.data?.totalElements ?? 0;
  const quarantine = q.data?.quarantineOpen ?? 0;
  return (
    <Link
      to="/operator/queue"
      className={`counter ${queue + quarantine > 0 ? "counter-hot" : ""}`}
      data-testid="operator-counter"
    >
      Проблем: {queue} · Карантин: {quarantine}
    </Link>
  );
}

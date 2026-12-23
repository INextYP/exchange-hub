import { client, unwrap, unwrapVoid } from "./client";
import type {
  AuditPage,
  CompletionReport,
  CreateTaskResponse,
  CurrentUser,
  DemoFaults,
  DemoScenario,
  DemoScenarioRun,
  IntegrationStatus,
  ProblemKind,
  ProblemQueue,
  QuarantineItem,
  QuarantinePage,
  ReconciliationAction,
  ReconciliationItem,
  ReconciliationRun,
  SimilarTaskHint,
  TaskDetails,
  TaskInput,
  TaskListParams,
  TaskPage,
  TaskView,
} from "./types";

export const api = {
  me: (): Promise<CurrentUser> => unwrap(client.GET("/api/auth/me")),
  login: async (username: string, password: string): Promise<CurrentUser> => {
    const u = await unwrap(client.POST("/api/auth/login", { body: { username, password } }));
    return u;
  },
  logout: (): Promise<void> => unwrapVoid(client.POST("/api/auth/logout")),

  listTasks: (params: TaskListParams): Promise<TaskPage> =>
    unwrap(client.GET("/api/tasks", { params: { query: params } })),
  getTask: (id: string): Promise<TaskView> =>
    unwrap(client.GET("/api/tasks/{taskId}", { params: { path: { taskId: id } } })),
  createTask: (key: string, body: TaskInput): Promise<CreateTaskResponse> =>
    unwrap(
      client.POST("/api/tasks", { params: { header: { "Idempotency-Key": key } }, body }),
    ),
  findSimilar: (body: TaskInput): Promise<SimilarTaskHint[]> =>
    unwrap(client.POST("/api/tasks/similar", { body })),
  acknowledgeRejection: (id: string, expectedVersion: number): Promise<TaskView> =>
    unwrap(
      client.POST("/api/tasks/{taskId}/acknowledge", {
        params: { path: { taskId: id } },
        body: { expectedVersion },
      }),
    ),

  getQueue: (p: { page: number; size: number; problem?: ProblemKind }): Promise<ProblemQueue> =>
    unwrap(client.GET("/api/operator/queue", { params: { query: p } })),
  getDetails: (id: string): Promise<TaskDetails> =>
    unwrap(client.GET("/api/operator/tasks/{taskId}", { params: { path: { taskId: id } } })),
  getIntegrationStatus: (): Promise<IntegrationStatus> =>
    unwrap(client.GET("/api/operator/integration-status")),
  retryTask: (id: string, expectedVersion: number, comment?: string): Promise<TaskDetails> =>
    unwrap(
      client.POST("/api/operator/tasks/{taskId}/retry", {
        params: { path: { taskId: id } },
        body: { expectedVersion, comment: comment || undefined },
      }),
    ),
  closeManually: (id: string, expectedVersion: number, reason: string): Promise<TaskDetails> =>
    unwrap(
      client.POST("/api/operator/tasks/{taskId}/close", {
        params: { path: { taskId: id } },
        body: { expectedVersion, reason },
      }),
    ),
  resolveDiscrepancy: (
    id: string,
    expectedVersion: number,
    resolution: "ACCEPT_EXTERNAL_RESULT" | "KEEP_CLOSED" | "ACKNOWLEDGE",
    comment: string,
  ): Promise<TaskDetails> =>
    unwrap(
      client.POST("/api/operator/tasks/{taskId}/resolve-discrepancy", {
        params: { path: { taskId: id } },
        body: { expectedVersion, resolution, comment },
      }),
    ),
  acknowledgeRejectionByOperator: (
    id: string,
    expectedVersion: number,
    comment: string,
  ): Promise<TaskDetails> =>
    unwrap(
      client.POST("/api/operator/tasks/{taskId}/acknowledge-rejection", {
        params: { path: { taskId: id } },
        body: { expectedVersion, comment },
      }),
    ),

  listQuarantine: (p: { page: number; size: number; resolved: boolean }): Promise<QuarantinePage> =>
    unwrap(client.GET("/api/operator/quarantine", { params: { query: p } })),
  resolveQuarantine: (id: string, comment: string): Promise<QuarantineItem> =>
    unwrap(
      client.POST("/api/operator/quarantine/{quarantineId}/resolve", {
        params: { path: { quarantineId: id } },
        body: { comment },
      }),
    ),
  reprocessQuarantine: (id: string, comment: string): Promise<{ status: string }> =>
    unwrap(
      client.POST("/api/operator/quarantine/{quarantineId}/reprocess", {
        params: { path: { quarantineId: id } },
        body: { comment },
      }),
    ),

  startReconciliation: (): Promise<ReconciliationRun> =>
    unwrap(client.POST("/api/reconciliation/runs")),
  latestReconciliation: (): Promise<ReconciliationRun | null> =>
    client.GET("/api/reconciliation/runs/latest").then((r) => {
      if (r.response.status === 404) return null;
      return unwrap(Promise.resolve(r));
    }),
  actOnReconciliationItem: (
    itemId: string,
    action: ReconciliationAction,
    expectedVersion: number,
    comment?: string,
  ): Promise<ReconciliationItem> =>
    unwrap(
      client.POST("/api/reconciliation/items/{itemId}/actions", {
        params: { path: { itemId } },
        body: { action, expectedVersion, comment: comment || undefined },
      }),
    ),

  completionReport: (from: string, to: string): Promise<CompletionReport> =>
    unwrap(client.GET("/api/reports/completion", { params: { query: { from, to } } })),

  listAudit: (p: {
    page: number;
    size: number;
    taskId?: string;
    actor?: string;
    from?: string;
    to?: string;
  }): Promise<AuditPage> => unwrap(client.GET("/api/audit", { params: { query: p } })),

  demoScenarios: (): Promise<DemoScenario[]> => unwrap(client.GET("/api/demo/scenarios")),
  runDemoScenario: (id: DemoScenario["id"]): Promise<DemoScenarioRun> =>
    unwrap(
      client.POST("/api/demo/scenarios/{scenarioId}/run", {
        params: { path: { scenarioId: id } },
      }),
    ),
  demoExecutions: (
    taskId: string,
  ): Promise<{ operationKey: string; executionCount: number; submissions: number; executedAt?: string | null }> =>
    unwrap(
      client.GET("/api/demo/tasks/{taskId}/executions", { params: { path: { taskId } } }),
    ),
  forgetDemoOperation: (taskId: string): Promise<void> =>
    unwrapVoid(
      client.POST("/api/demo/tasks/{taskId}/forget", { params: { path: { taskId } } }),
    ),
  getDemoFaults: (): Promise<DemoFaults> => unwrap(client.GET("/api/demo/faults")),
  setDemoFaults: (body: DemoFaults): Promise<DemoFaults> =>
    unwrap(client.PUT("/api/demo/faults", { body })),
  resetDemoFaults: (): Promise<DemoFaults> => unwrap(client.POST("/api/demo/faults/reset")),
  injectGarbage: (): Promise<void> => unwrapVoid(client.POST("/api/demo/inject-garbage")),
};

export type Api = typeof api;

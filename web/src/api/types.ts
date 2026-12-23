import type { components } from "./generated/schema";

type S = components["schemas"];

export type Role = S["Role"];
export type CurrentUser = S["CurrentUser"];
export type TaskView = S["TaskView"];
export type TaskInput = S["TaskInput"];
export type TaskState = S["TaskState"];
export type TaskPage = S["TaskPage"];
export type OperationType = S["OperationType"];
export type UserStatus = S["UserStatus"];
export type TaskDetails = S["TaskDetails"];
export type Attempt = S["Attempt"];
export type InboundMessage = S["InboundMessage"];
export type AuditEntry = S["AuditEntry"];
export type AuditPage = S["AuditPage"];
export type ProblemQueue = S["ProblemQueue"];
export type ProblemKind = S["ProblemKind"];
export type QuarantineItem = S["QuarantineItem"];
export type QuarantinePage = S["QuarantinePage"];
export type ReconciliationRun = S["ReconciliationRun"];
export type ReconciliationAttempt = S["ReconciliationAttempt"];
export type ReconciliationState = S["ReconciliationState"];
export type ReconciliationItem = S["ReconciliationItem"];
export type ReconciliationAction = S["ReconciliationAction"];
export type CompletionReport = S["CompletionReport"];
export type IntegrationStatus = S["IntegrationStatus"];
export type DemoScenario = S["DemoScenario"];
export type DemoScenarioRun = S["DemoScenarioRun"];
export type DemoFaults = S["DemoFaults"];
export type SimilarTaskHint = S["SimilarTaskHint"];
export type CreateTaskResponse = S["CreateTaskResponse"];

export type TaskListParams = {
  page?: number;
  size?: number;
  state?: TaskState[];
  operationType?: OperationType;
  initiator?: string;
  actionRequired?: boolean;
  attentionRequired?: boolean;
  discrepancy?: boolean;
  q?: string;
  createdFrom?: string;
  createdTo?: string;
  sort?: "createdAt,desc" | "createdAt,asc" | "updatedAt,desc";
};

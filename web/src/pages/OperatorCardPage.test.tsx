import { render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { MemoryRouter, Route, Routes } from "react-router-dom";
import { QueryClientProvider } from "@tanstack/react-query";
import { beforeEach, describe, expect, it, vi } from "vitest";

vi.mock("../api/endpoints", () => ({
  api: {
    me: vi.fn(),
    getDetails: vi.fn(),
    closeManually: vi.fn(),
    retryTask: vi.fn(),
    resolveDiscrepancy: vi.fn(),
    acknowledgeRejectionByOperator: vi.fn(),
    demoExecutions: vi.fn(),
    forgetDemoOperation: vi.fn(),
    demoScenarios: vi.fn(),
  },
}));

import { api } from "../api/endpoints";
import { ApiError } from "../api/client";
import { AuthProvider } from "../auth";
import { makeQueryClient } from "../queryClient";
import { InboundRow, OperatorCardPage } from "./OperatorCardPage";

const TASK_ID = "11111111-1111-4111-8111-111111111111";

function details(version: number, over: Record<string, unknown> = {}, taskOver: Record<string, unknown> = {}) {
  return {
    task: {
      id: TASK_ID,
      operationType: "ISSUE_CERTIFICATE",
      reference: "REF-001",
      initiator: "initiator1",
      state: "ACCEPTED",
      userStatus: "ACCEPTED_EXTERNALLY",
      version,
      createdAt: "2026-01-01T00:00:00Z",
      updatedAt: "2026-01-01T00:00:00Z",
      ...taskOver,
    },
    operationKey: "op-key",
    allowedActions: ["CLOSE_MANUALLY"],
    attempts: [],
    inboundMessages: [],
    audit: [],
    ...over,
  };
}

function setup() {
  const client = makeQueryClient();
  const user = userEvent.setup();
  render(
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={[`/operator/tasks/${TASK_ID}`]}>
        <AuthProvider>
          <Routes>
            <Route path="/operator/tasks/:taskId" element={<OperatorCardPage />} />
            <Route path="/reconciliation" element={<p>RECON</p>} />
          </Routes>
        </AuthProvider>
      </MemoryRouter>
    </QueryClientProvider>,
  );
  return { client, user };
}

beforeEach(() => {
  vi.resetAllMocks();
  vi.mocked(api.demoExecutions).mockRejectedValue(new ApiError(404, {}));
  vi.mocked(api.me).mockResolvedValue({ username: "operator1", role: "OPERATOR" } as never);
  vi.mocked(api.demoScenarios).mockResolvedValue([] as never);
});

describe("operator card: optimistic lock uses the version seen when the dialog opened", () => {
  it("sends N even when the card refetched N+1 while the dialog was open", async () => {
    vi.mocked(api.getDetails).mockResolvedValue(details(5) as never);
    vi.mocked(api.closeManually).mockResolvedValue(details(6) as never);
    const { client, user } = setup();
    await user.click(await screen.findByRole("button", { name: "Закрыть вручную" }));
    // the poll brings a newer version while the operator is still typing the reason
    vi.mocked(api.getDetails).mockResolvedValue(details(6) as never);
    await client.invalidateQueries({ queryKey: ["operator"] });
    await waitFor(() => expect(screen.getByText("6")).toBeInTheDocument());
    await user.type(screen.getByLabelText("Причина"), "внешняя система молчит");
    await user.click(screen.getAllByRole("button", { name: "Закрыть вручную" }).at(-1)!);
    await waitFor(() => expect(api.closeManually).toHaveBeenCalledTimes(1));
    expect(vi.mocked(api.closeManually).mock.calls[0][1]).toBe(5);
  });

  it("shows the stale text on 409", async () => {
    vi.mocked(api.getDetails).mockResolvedValue(details(5) as never);
    vi.mocked(api.closeManually).mockRejectedValue(new ApiError(409, { code: "VERSION_CONFLICT" }));
    const { user } = setup();
    await user.click(await screen.findByRole("button", { name: "Закрыть вручную" }));
    await user.type(screen.getByLabelText("Причина"), "внешняя система молчит");
    await user.click(screen.getAllByRole("button", { name: "Закрыть вручную" }).at(-1)!);
    expect(await screen.findByRole("alert")).toHaveTextContent("Задание уже изменилось: обновите карточку и повторите действие");
  });
});

describe("inbound messages: why not applied", () => {
  const base = { id: "m1", receivedAt: "2026-01-01T00:00:00Z", rawBody: "{}", sequence: 3 };
  it("labels a skipped message «Почему не применено»", () => {
    render(<InboundRow m={{ ...base, decision: "IGNORED_DUPLICATE", decisionNote: "дубль" } as never} />);
    expect(screen.getByTestId("decision-note")).toHaveTextContent("Почему не применено: дубль");
  });
  it("does not say «не применено» for an applied message, a note is just a note", () => {
    render(<InboundRow m={{ ...base, decision: "APPLIED", decisionNote: "ok" } as never} />);
    expect(screen.getByTestId("decision-note")).toHaveTextContent("Примечание: ok");
    expect(screen.queryByText(/Почему не применено/)).toBeNull();
  });
  it("shows no note line for an applied message without a note", () => {
    render(<InboundRow m={{ ...base, decision: "APPLIED" } as never} />);
    expect(screen.queryByTestId("decision-note")).toBeNull();
  });
});

describe("operator card: demo block (H21)", () => {
  const missing = { demoScenario: "MISSING_EXTERNALLY" };
  it("shows the execution counter and an active «Забыть» button for an accepted MISSING_EXTERNALLY task", async () => {
    vi.mocked(api.getDetails).mockResolvedValue(details(3, {}, missing) as never);
    vi.mocked(api.demoExecutions).mockResolvedValue({ operationKey: "k", executionCount: 1, submissions: 2 } as never);
    vi.mocked(api.forgetDemoOperation).mockResolvedValue(undefined as never);
    const { user } = setup();
    expect(await screen.findByTestId("execution-counter")).toHaveTextContent("исполнений 1");
    const btn = screen.getByRole("button", { name: "Забыть во внешней системе" });
    expect(btn).toBeEnabled();
    await user.click(btn);
    await waitFor(() => expect(api.forgetDemoOperation).toHaveBeenCalledWith(TASK_ID));
    expect(await screen.findByRole("link", { name: "запустите сверку" })).toBeInTheDocument();
  });

  it("keeps «Забыть» disabled while the task is not yet accepted", async () => {
    vi.mocked(api.getDetails).mockResolvedValue(details(1, { allowedActions: [] }, { ...missing, state: "PENDING_DISPATCH" }) as never);
    setup();
    const btn = await screen.findByRole("button", { name: "Забыть во внешней системе" });
    expect(btn).toBeDisabled();
  });

  it("shows 404 from forget as «Внешняя система ещё не знает это задание»", async () => {
    vi.mocked(api.getDetails).mockResolvedValue(details(3, {}, missing) as never);
    vi.mocked(api.forgetDemoOperation).mockRejectedValue(new ApiError(404, { detail: "The emulator does not know this operation" }));
    const { user } = setup();
    await user.click(await screen.findByRole("button", { name: "Забыть во внешней системе" }));
    expect(await screen.findByRole("alert")).toHaveTextContent("Внешняя система ещё не знает это задание");
  });

  it("has no demo block for an ordinary task, nor «Забыть» for another scenario", async () => {
    vi.mocked(api.getDetails).mockResolvedValue(details(3) as never);
    setup();
    await screen.findByText(/REF-001/);
    expect(screen.queryByTestId("demo-block")).toBeNull();
  });

  it("has the counter but no «Забыть» for a LOST_RESPONSE task", async () => {
    vi.mocked(api.getDetails).mockResolvedValue(details(3, {}, { demoScenario: "LOST_RESPONSE" }) as never);
    vi.mocked(api.demoExecutions).mockResolvedValue({ operationKey: "k", executionCount: 1, submissions: 2 } as never);
    setup();
    expect(await screen.findByTestId("execution-counter")).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Забыть во внешней системе" })).toBeNull();
  });
});

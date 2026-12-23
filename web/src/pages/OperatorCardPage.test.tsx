import { render, screen, waitFor, within } from "@testing-library/react";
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

describe("operator card: labelled badges and Russian names for codes", () => {
  const userStatus = { code: "ACCEPTED_BY_EXTERNAL", label: "Принято внешней системой", tone: "info", hint: "ждём результат" };

  it("labels the technical state and the initiator-facing badge", async () => {
    vi.mocked(api.getDetails).mockResolvedValue(details(1, {}, { userStatus }) as never);
    setup();
    const state = await screen.findByTestId("state-pair");
    expect(state).toHaveTextContent("Состояние:");
    expect(state).toHaveTextContent("Принято внешней системой");
    expect(state).toHaveTextContent("ACCEPTED");
    const sees = screen.getByTestId("initiator-sees");
    expect(sees).toHaveTextContent("Инициатор видит:");
    expect(within(sees).getByTestId("status-badge")).toHaveAttribute("data-tone", "info");
  });

  it("shows the Russian name for IN_FLIGHT and keeps the code small", async () => {
    const attempts = [
      { attemptId: "a1", kind: "SUBMIT", trigger: "AUTO", startedAt: "2026-01-01T00:00:00Z", outcome: "IN_FLIGHT" },
    ];
    vi.mocked(api.getDetails).mockResolvedValue(details(1, { attempts }, { userStatus }) as never);
    setup();
    const cell = await screen.findByTestId("attempt-outcome");
    expect(cell).toHaveTextContent("в процессе — ответ ещё не получен");
    const small = within(cell).getByTestId("code-small");
    expect(small).toHaveTextContent("IN_FLIGHT");
    const row = screen.getByTestId("attempt-row");
    expect(row).toHaveTextContent("Отправка");
    expect(row).toHaveTextContent("автоматически");
  });

  it("translates known audit actions and falls back to the code for unknown ones", async () => {
    const audit = [
      { id: 1, at: "2026-01-01T00:00:00Z", actor: "x", action: "DEMO_SCENARIO_RUN", fromState: "PENDING_DISPATCH", toState: "ACCEPTED" },
      { id: 2, at: "2026-01-01T00:00:01Z", actor: "x", action: "SOMETHING_NEW" },
    ];
    vi.mocked(api.getDetails).mockResolvedValue(details(1, { audit }, { userStatus }) as never);
    setup();
    const cells = await screen.findAllByTestId("audit-action");
    expect(cells[0]).toHaveTextContent("Запуск демо-сценария");
    expect(cells[1]).toHaveTextContent("SOMETHING_NEW");
    expect(within(cells[1]).queryByTestId("code-small")).toBeNull();
    expect(screen.getAllByText(/Ожидает отправки/).length).toBeGreaterThan(0);
  });
});

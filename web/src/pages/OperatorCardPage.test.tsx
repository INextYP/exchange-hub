import { render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { MemoryRouter, Route, Routes } from "react-router-dom";
import { QueryClientProvider } from "@tanstack/react-query";
import { beforeEach, describe, expect, it, vi } from "vitest";

vi.mock("../api/endpoints", () => ({
  api: {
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
        <Routes>
          <Route path="/operator/tasks/:taskId" element={<OperatorCardPage />} />
        </Routes>
      </MemoryRouter>
    </QueryClientProvider>,
  );
  return { client, user };
}

beforeEach(() => {
  vi.resetAllMocks();
  vi.mocked(api.demoExecutions).mockRejectedValue(new ApiError(404, {}));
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

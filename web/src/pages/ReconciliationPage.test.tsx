import { render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { MemoryRouter } from "react-router-dom";
import { QueryClientProvider } from "@tanstack/react-query";
import { beforeEach, describe, expect, it, vi } from "vitest";

vi.mock("../api/endpoints", () => ({
  api: { latestReconciliation: vi.fn(), startReconciliation: vi.fn(), actOnReconciliationItem: vi.fn() },
}));
vi.mock("../auth", () => ({ useAuth: () => ({ user: { role: "OPERATOR", username: "operator1" } }) }));

import { ApiError } from "../api/client";
import { api } from "../api/endpoints";
import { makeQueryClient } from "../queryClient";
import { ReconciliationPage } from "./ReconciliationPage";

const base = { id: "r-1", startedAt: "2026-01-01T12:00:00Z", startedBy: "operator1", checked: 0, matched: 0, items: [] };
const item = {
  id: "i-1", taskId: "11111111-2222-3333-4444-555555555555", type: "MISSING_EXTERNALLY", ourState: "ACCEPTED", externalState: null,
  taskVersion: 3, externalExecutionCount: null, suggestedActions: ["RETRY_SEND"], resolvedAction: null, resolvedBy: null, resolvedAt: null,
};
const completed = { ...base, status: "COMPLETED", finishedAt: "2026-01-01T12:00:10Z", checked: 5, matched: 4, items: [item] };
const attemptRunning = { id: "r-2", status: "RUNNING", startedAt: "2026-01-01T13:00:00Z", startedBy: "operator2", finishedAt: null, failure: null };
const attemptFailed = { id: "r-2", status: "FAILED", startedAt: "2026-01-01T13:00:00Z", startedBy: "operator2", finishedAt: "2026-01-01T13:00:03Z", failure: "процесс перезапущен" };
const idle = { lastCompleted: completed, currentAttempt: null };
const running = { lastCompleted: completed, currentAttempt: attemptRunning };

function mount() {
  return render(
    <QueryClientProvider client={makeQueryClient()}>
      <MemoryRouter>
        <ReconciliationPage />
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

beforeEach(() => vi.resetAllMocks());

describe("reconciliation page (H30/H31: a background run beside the last completed one)", () => {
  it("shows who started the running run and when, keeps the last completed table, disables the button, and updates when it completes", async () => {
    const done = { lastCompleted: { ...completed, id: "r-2", checked: 6 }, currentAttempt: null };
    vi.mocked(api.latestReconciliation).mockResolvedValueOnce(running as never).mockResolvedValue(done as never);
    mount();

    expect(await screen.findByTestId("recon-running")).toHaveTextContent("Идёт сверка… (запустил operator2 в ");
    expect(screen.getAllByTestId("recon-item")).toHaveLength(1); // the open discrepancy is still there
    expect(screen.getByRole("button", { name: "Идёт сверка…" })).toBeDisabled();

    // it asks again by itself until the run is completed
    expect(await screen.findByText(/Проверено: 6/, undefined, { timeout: 4000 })).toBeInTheDocument();
    expect(screen.queryByTestId("recon-running")).toBeNull();
    expect(screen.getByRole("button", { name: "Запустить сверку" })).toBeEnabled();
  }, 8000);

  it("starts a run and then waits for it", async () => {
    vi.mocked(api.latestReconciliation).mockResolvedValueOnce(idle as never).mockResolvedValue(running as never);
    vi.mocked(api.startReconciliation).mockResolvedValue({ ...base, status: "RUNNING", finishedAt: null } as never);
    const user = userEvent.setup();
    mount();

    await user.click(await screen.findByRole("button", { name: "Запустить сверку" }));

    expect(await screen.findByTestId("recon-running")).toBeInTheDocument();
    expect(api.startReconciliation).toHaveBeenCalledTimes(1);
  });

  it("shows a failed attempt with the reason above the still open discrepancies and lets the operator start another", async () => {
    vi.mocked(api.latestReconciliation).mockResolvedValue({ lastCompleted: completed, currentAttempt: attemptFailed } as never);
    mount();

    expect(await screen.findByTestId("recon-failed")).toHaveTextContent("Последний запуск не удался: процесс перезапущен");
    expect(screen.getAllByTestId("recon-item")).toHaveLength(1);
    expect(screen.getByRole("button", { name: "Запустить сверку" })).toBeEnabled();
  });

  it("shows a failed first attempt when nothing was ever completed", async () => {
    vi.mocked(api.latestReconciliation).mockResolvedValue({ lastCompleted: null, currentAttempt: attemptFailed } as never);
    mount();

    expect(await screen.findByTestId("recon-failed")).toHaveTextContent("Запустите сверку заново");
    expect(screen.queryByTestId("recon-item")).toBeNull();
  });

  it("explains a refused second start in plain words and shows the run that is going", async () => {
    vi.mocked(api.latestReconciliation).mockResolvedValueOnce(idle as never).mockResolvedValue(running as never);
    vi.mocked(api.startReconciliation).mockRejectedValue(new ApiError(409, { code: "RECONCILIATION_RUNNING", detail: "A reconciliation is already running" }));
    const user = userEvent.setup();
    mount();

    await user.click(await screen.findByRole("button", { name: "Запустить сверку" }));

    expect(await screen.findByRole("alert")).toHaveTextContent("Сверка уже идёт");
    await waitFor(() => expect(screen.getByTestId("recon-running")).toBeInTheDocument());
  });

  it("says that the demo data is still loading when the start is refused for that", async () => {
    vi.mocked(api.latestReconciliation).mockResolvedValue({ lastCompleted: null, currentAttempt: null } as never);
    vi.mocked(api.startReconciliation).mockRejectedValue(new ApiError(409, { code: "DEMO_SEED_RUNNING" }));
    const user = userEvent.setup();
    mount();

    await user.click(await screen.findByRole("button", { name: "Запустить сверку" }));

    expect(await screen.findByRole("alert")).toHaveTextContent("ещё загружаются");
  });
});

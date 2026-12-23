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
const running = { ...base, status: "RUNNING", finishedAt: null };
const finished = { ...base, status: "FINISHED", finishedAt: "2026-01-01T12:00:10Z", checked: 5, matched: 5 };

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

describe("reconciliation page (H30: a background run)", () => {
  it("shows the running run with who and when, disables the button, and shows the result when it finishes", async () => {
    vi.mocked(api.latestReconciliation).mockResolvedValueOnce(running as never).mockResolvedValue(finished as never);
    mount();

    expect(await screen.findByTestId("recon-running")).toHaveTextContent("Идёт сверка");
    expect(screen.getByTestId("recon-running")).toHaveTextContent("operator1");
    expect(screen.getByRole("button", { name: "Идёт сверка…" })).toBeDisabled();

    // it asks again by itself until the run is finished
    expect(await screen.findByText(/Проверено: 5/, undefined, { timeout: 4000 })).toBeInTheDocument();
    expect(screen.queryByTestId("recon-running")).toBeNull();
    expect(screen.getByRole("button", { name: "Запустить сверку" })).toBeEnabled();
  }, 8000);

  it("starts a run and then waits for it", async () => {
    vi.mocked(api.latestReconciliation).mockResolvedValueOnce(finished as never).mockResolvedValue(running as never);
    vi.mocked(api.startReconciliation).mockResolvedValue(running as never);
    const user = userEvent.setup();
    mount();

    await user.click(await screen.findByRole("button", { name: "Запустить сверку" }));

    expect(await screen.findByTestId("recon-running")).toBeInTheDocument();
    expect(api.startReconciliation).toHaveBeenCalledTimes(1);
  });

  it("shows a failed run with the reason and lets the operator start another", async () => {
    vi.mocked(api.latestReconciliation).mockResolvedValue({
      ...base,
      status: "FAILED",
      failure: "The external system is unavailable",
      finishedAt: "2026-01-01T12:00:03Z",
    } as never);
    mount();

    expect(await screen.findByTestId("recon-failed")).toHaveTextContent("The external system is unavailable");
    expect(screen.getByRole("button", { name: "Запустить сверку" })).toBeEnabled();
  });

  it("explains a refused second start in plain words and shows the run that is going", async () => {
    vi.mocked(api.latestReconciliation).mockResolvedValueOnce(finished as never).mockResolvedValue(running as never);
    vi.mocked(api.startReconciliation).mockRejectedValue(new ApiError(409, { code: "RECONCILIATION_RUNNING", detail: "A reconciliation is already running" }));
    const user = userEvent.setup();
    mount();

    await user.click(await screen.findByRole("button", { name: "Запустить сверку" }));

    expect(await screen.findByRole("alert")).toHaveTextContent("Сверка уже идёт");
    await waitFor(() => expect(screen.getByTestId("recon-running")).toBeInTheDocument());
  });

  it("says that the demo data is still loading when the start is refused for that", async () => {
    vi.mocked(api.latestReconciliation).mockResolvedValue(null as never);
    vi.mocked(api.startReconciliation).mockRejectedValue(new ApiError(409, { code: "DEMO_SEED_RUNNING" }));
    const user = userEvent.setup();
    mount();

    await user.click(await screen.findByRole("button", { name: "Запустить сверку" }));

    expect(await screen.findByRole("alert")).toHaveTextContent("ещё загружаются");
  });
});

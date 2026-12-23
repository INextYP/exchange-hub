import { render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { MemoryRouter } from "react-router-dom";
import { QueryClientProvider } from "@tanstack/react-query";
import { beforeEach, describe, expect, it, vi } from "vitest";

vi.mock("../api/endpoints", () => ({
  api: {
    demoScenarios: vi.fn(),
    runDemoScenario: vi.fn(),
    demoExecutions: vi.fn(),
    getDetails: vi.fn(),
    getDemoFaults: vi.fn(),
    forgetDemoOperation: vi.fn(),
    resetDemoFaults: vi.fn(),
  },
}));

import { api } from "../api/endpoints";
import { makeQueryClient } from "../queryClient";
import { DemoPage } from "./DemoPage";

const scenario = {
  id: "LOST_RESPONSE",
  title: "Потеря ответа",
  decision: "D03",
  description: "desc",
  watch: ["смотрите"],
};

function mount() {
  return render(
    <QueryClientProvider client={makeQueryClient()}>
      <MemoryRouter>
        <DemoPage />
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

beforeEach(() => {
  vi.resetAllMocks();
  window.sessionStorage.clear();
  vi.mocked(api.demoScenarios).mockResolvedValue([scenario] as never);
  vi.mocked(api.getDemoFaults).mockResolvedValue({} as never);
  vi.mocked(api.getDetails).mockResolvedValue({ task: { state: "ACCEPTED" } } as never);
  vi.mocked(api.demoExecutions).mockResolvedValue({ operationKey: "k", executionCount: 1, submissions: 1 } as never);
});

describe("demo page", () => {
  it("shows the run-one-at-a-time note on every scenario", async () => {
    mount();
    expect(await screen.findByTestId("one-at-a-time")).toHaveTextContent("Запускайте сценарии по одному и дождитесь итога предыдущего");
  });

  it("keeps the last run after leaving and coming back to the page", async () => {
    vi.mocked(api.runDemoScenario).mockResolvedValue({ scenarioId: "LOST_RESPONSE", taskId: "t-1", faults: {}, message: "ok" } as never);
    const user = userEvent.setup();
    const first = mount();
    await user.click(await screen.findByRole("button", { name: "Запустить" }));
    expect(await screen.findByRole("link", { name: "Открыть карточку созданного задания" })).toBeInTheDocument();
    first.unmount();
    mount();
    expect(await screen.findByRole("link", { name: "Открыть карточку созданного задания" })).toHaveAttribute("href", "/operator/tasks/t-1");
    await waitFor(() => expect(api.runDemoScenario).toHaveBeenCalledTimes(1));
  });
});

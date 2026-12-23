import { render, screen } from "@testing-library/react";
import { MemoryRouter } from "react-router-dom";
import { QueryClientProvider } from "@tanstack/react-query";
import { beforeEach, describe, expect, it, vi } from "vitest";

vi.mock("../api/endpoints", () => ({ api: { listTasks: vi.fn() } }));
const auth = vi.hoisted(() => ({ user: { role: "INITIATOR", username: "initiator1" } as Record<string, unknown> }));
vi.mock("../auth", () => ({ useAuth: () => ({ user: auth.user }) }));

import { api } from "../api/endpoints";
import { makeQueryClient } from "../queryClient";
import { MyTasksPage } from "./MyTasksPage";

function mount() {
  return render(
    <QueryClientProvider client={makeQueryClient()}>
      <MemoryRouter>
        <MyTasksPage />
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

beforeEach(() => {
  vi.resetAllMocks();
  vi.mocked(api.listTasks).mockResolvedValue({ items: [], page: 0, size: 20, totalElements: 0, totalPages: 0, totalExact: true } as never);
});

describe("empty list of the initiator", () => {
  it("says nothing special when there are simply no tasks", async () => {
    auth.user = { role: "INITIATOR", username: "initiator1" };
    mount();
    expect(await screen.findByText("Заданий нет")).toBeInTheDocument();
    expect(screen.queryByTestId("system-notice")).toBeNull();
  });

  it("explains the empty list when the demo data failed to load (H29, H30)", async () => {
    auth.user = { role: "INITIATOR", username: "initiator1", systemNotice: "the app database has 5000 tasks, but the emulator did not receive 100 operations" };
    mount();
    expect(await screen.findByTestId("system-notice")).toHaveTextContent("демонстрационные данные не загрузились");
    expect(screen.getByTestId("system-notice")).toHaveTextContent("the emulator did not receive 100 operations");
  });
});

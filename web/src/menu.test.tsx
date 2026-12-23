import { render, screen } from "@testing-library/react";
import { MemoryRouter } from "react-router-dom";
import { QueryClientProvider } from "@tanstack/react-query";
import { describe, expect, it, vi } from "vitest";
import { menuFor } from "./menu";

vi.mock("./api/endpoints", () => ({
  api: {
    me: vi.fn(),
    listTasks: vi.fn().mockResolvedValue({ items: [], page: 0, size: 1, totalElements: 0, totalExact: true, totalPages: 0 }),
    getQueue: vi.fn().mockResolvedValue({ items: [], page: 0, size: 1, totalElements: 0, quarantineOpen: 0 }),
    getIntegrationStatus: vi.fn().mockResolvedValue({ clientTokenRejected: false, waitingTasks: 0 }),
    demoScenarios: vi.fn().mockRejectedValue(new Error("no demo")),
  },
}));

import { api } from "./api/endpoints";
import { App } from "./App";
import { AuthProvider } from "./auth";
import { makeQueryClient } from "./queryClient";

function renderAt(path: string) {
  return render(
    <QueryClientProvider client={makeQueryClient()}>
      <MemoryRouter initialEntries={[path]}>
        <AuthProvider>
          <App />
        </AuthProvider>
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

describe("role menu", () => {
  it("initiator menu has no operator or supervisor items", () => {
    const labels = menuFor("INITIATOR").map((m) => m.label);
    expect(labels).toEqual(["Новое задание", "Мои задания"]);
  });

  it("operator and supervisor menus differ", () => {
    expect(menuFor("OPERATOR").map((m) => m.label)).toContain("Карантин");
    expect(menuFor("SUPERVISOR").map((m) => m.label)).toContain("Журнал аудита");
    expect(menuFor("SUPERVISOR").map((m) => m.label)).not.toContain("Карантин");
    expect(menuFor("OPERATOR").map((m) => m.label)).not.toContain("Журнал аудита");
  });

  it("initiator opening an operator route sees «Нет доступа» and no operator menu", async () => {
    vi.mocked(api.me).mockResolvedValue({ username: "initiator1", displayName: "Инициатор 1", role: "INITIATOR" });
    renderAt("/operator/queue");
    expect(await screen.findByRole("heading", { name: "Нет доступа" })).toBeInTheDocument();
    const nav = screen.getByRole("navigation", { name: "Меню" });
    expect(nav).toHaveTextContent("Мои задания");
    expect(nav).not.toHaveTextContent("Очередь проблем");
    expect(nav).not.toHaveTextContent("Карантин");
    expect(screen.getByTestId("action-counter")).toHaveTextContent("Нужно ваше действие: 0");
  });
});

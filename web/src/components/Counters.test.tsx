import { render, screen } from "@testing-library/react";
import { QueryClientProvider } from "@tanstack/react-query";
import { MemoryRouter } from "react-router-dom";
import { beforeEach, describe, expect, it, vi } from "vitest";

vi.mock("../api/endpoints", () => ({ api: { listTasks: vi.fn() } }));

import { api } from "../api/endpoints";
import { makeQueryClient } from "../queryClient";
import { ActionRequiredCounter } from "./Counters";

function mount() {
  render(
    <QueryClientProvider client={makeQueryClient()}>
      <MemoryRouter>
        <ActionRequiredCounter />
      </MemoryRouter>
    </QueryClientProvider>,
  );
}
const page = (totalElements: number, totalExact: boolean) =>
  vi.mocked(api.listTasks).mockResolvedValue({ items: [], page: 0, size: 1, totalElements, totalPages: 1, totalExact } as never);

beforeEach(() => vi.resetAllMocks());

describe("action-required counter", () => {
  it("shows an exact count as it is", async () => {
    page(7, true);
    mount();
    expect((await screen.findByTestId("action-counter")).textContent).toBe("Нужно ваше действие: 7");
  });

  it("shows 1000+ when the server stopped counting at its cap", async () => {
    page(1001, false);
    mount();
    expect((await screen.findByTestId("action-counter")).textContent).toBe("Нужно ваше действие: 1000+");
  });
});

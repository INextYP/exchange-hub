import { render, screen } from "@testing-library/react";
import { QueryClientProvider } from "@tanstack/react-query";
import { beforeEach, describe, expect, it, vi } from "vitest";

vi.mock("../api/endpoints", () => ({ api: { getIntegrationStatus: vi.fn(), me: vi.fn() } }));

import { api } from "../api/endpoints";
import { AuthProvider } from "../auth";
import { makeQueryClient } from "../queryClient";
import { IntegrationBanner } from "./IntegrationBanner";

const NOW = Date.parse("2026-01-01T12:00:00Z");
const minutesAgo = (m: number) => new Date(NOW - m * 60_000).toISOString();

function mount(role: "OPERATOR" | "SUPERVISOR") {
  vi.mocked(api.me).mockResolvedValue({ username: "u", role } as never);
  render(
    <QueryClientProvider client={makeQueryClient()}>
      <AuthProvider>
        <IntegrationBanner now={() => NOW} />
      </AuthProvider>
    </QueryClientProvider>,
  );
}
const status = (sig: object | undefined) =>
  vi.mocked(api.getIntegrationStatus).mockResolvedValue({ clientTokenRejected: false, waitingTasks: 0, inboundSignatureRejections: sig } as never);

beforeEach(() => vi.resetAllMocks());

describe("D07 integration banner", () => {
  it("raises the red banner for a recent signature rejection", async () => {
    status({ total: 2, lastAt: minutesAgo(3), lastReason: "signature" });
    mount("OPERATOR");
    expect(await screen.findByTestId("integration-banner")).toHaveTextContent("неверная подпись");
  });

  it("no red banner when the last rejection is old; the operator gets a neutral line with the total", async () => {
    status({ total: 5, lastAt: minutesAgo(120), lastReason: "signature" });
    mount("OPERATOR");
    expect(await screen.findByTestId("signature-history")).toHaveTextContent("5");
    expect(screen.queryByTestId("integration-banner")).toBeNull();
  });

  it("the supervisor sees neither the banner nor the neutral line for old rejections", async () => {
    status({ total: 5, lastAt: minutesAgo(120), lastReason: "signature" });
    mount("SUPERVISOR");
    await vi.waitFor(() => expect(api.getIntegrationStatus).toHaveBeenCalled());
    await new Promise((r) => setTimeout(r, 50));
    expect(screen.queryByTestId("integration-banner")).toBeNull();
    expect(screen.queryByTestId("signature-history")).toBeNull();
  });

  it("nothing at all with no rejections", async () => {
    status({ total: 0 });
    mount("OPERATOR");
    await vi.waitFor(() => expect(api.getIntegrationStatus).toHaveBeenCalled());
    await new Promise((r) => setTimeout(r, 50));
    expect(screen.queryByTestId("integration-banner")).toBeNull();
    expect(screen.queryByTestId("signature-history")).toBeNull();
  });
});

describe("H29 demo seed failure", () => {
  it("explains an empty registry: the banner carries the reason and the way out", async () => {
    vi.mocked(api.getIntegrationStatus).mockResolvedValue({
      clientTokenRejected: false,
      waitingTasks: 0,
      demoSeedFailure: "emulator is down. Reset both databases and start again.",
    } as never);
    mount("SUPERVISOR");
    expect(await screen.findByTestId("demo-seed-failure")).toHaveTextContent("Засев демо-данных не удался: emulator is down.");
  });
});

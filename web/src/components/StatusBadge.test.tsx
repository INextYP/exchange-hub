import { render, screen } from "@testing-library/react";
import { describe, expect, it } from "vitest";
import { ACCEPTED_HINT_FALLBACK, StatusBadge } from "./StatusBadge";
import type { UserStatus } from "../api/types";

const accepted: UserStatus = {
  code: "ACCEPTED_BY_EXTERNAL",
  label: "Принято внешней системой",
  tone: "info",
  actionRequired: false,
  hint: "Внешняя система получила задание, ждём результат.",
};

describe("D02 accepted badge", () => {
  it("shows the server hint, is not green and never says Выполнено", () => {
    render(<StatusBadge status={accepted} />);
    const badge = screen.getByTestId("status-badge");
    expect(badge).toHaveTextContent("Принято внешней системой");
    expect(badge.textContent).not.toContain("Выполнено");
    expect(badge).not.toHaveClass("badge-success");
    expect(screen.getByTestId("status-hint")).toHaveTextContent("ждём результат");
  });

  it("falls back to the default text when hint is null", () => {
    render(<StatusBadge status={{ ...accepted, hint: null }} />);
    expect(screen.getByTestId("status-hint")).toHaveTextContent(ACCEPTED_HINT_FALLBACK);
  });

  it("downgrades a success tone to info for the accepted badge", () => {
    render(<StatusBadge status={{ ...accepted, tone: "success" }} />);
    expect(screen.getByTestId("status-badge")).toHaveClass("badge-info");
  });

  it("uses green only for the completed status", () => {
    render(<StatusBadge status={{ code: "COMPLETED", label: "Выполнено", tone: "success", actionRequired: false }} />);
    expect(screen.getByTestId("status-badge")).toHaveClass("badge-success");
  });
});

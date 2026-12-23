import { render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { MemoryRouter } from "react-router-dom";
import { QueryClientProvider } from "@tanstack/react-query";
import { beforeEach, describe, expect, it, vi } from "vitest";

vi.mock("../api/endpoints", () => ({
  api: { createTask: vi.fn(), findSimilar: vi.fn() },
}));

import { api } from "../api/endpoints";
import { ApiError } from "../api/client";
import { makeQueryClient } from "../queryClient";
import { FORBIDDEN_TEXT, KEY_REUSED_TEXT, NewTaskForm, RESTART_WARNING, RETRY_TEXT, SESSION_TEXT } from "./NewTaskPage";

const created = { task: { id: "11111111-1111-4111-8111-111111111111" }, replayed: false };

function setup(onCreated = vi.fn()) {
  const user = userEvent.setup();
  render(
    <QueryClientProvider client={makeQueryClient()}>
      <MemoryRouter>
        <NewTaskForm onCreated={onCreated} />
      </MemoryRouter>
    </QueryClientProvider>,
  );
  return { user, onCreated };
}

async function fill(user: ReturnType<typeof userEvent.setup>, ref = "REF-001") {
  await user.type(screen.getByLabelText("Ссылка"), ref);
}

const submitBtn = () => screen.getByRole("button", { name: /Отправ/ });

beforeEach(() => {
  vi.resetAllMocks();
  vi.mocked(api.findSimilar).mockResolvedValue([]);
});

describe("D01 new task form", () => {
  it("disables the submit button while the request is in flight", async () => {
    let resolve!: (v: typeof created) => void;
    vi.mocked(api.createTask).mockReturnValue(new Promise((r) => (resolve = r as never)));
    const { user } = setup();
    await fill(user);
    await user.click(submitBtn());
    expect(submitBtn()).toBeDisabled();
    await user.click(submitBtn());
    expect(api.createTask).toHaveBeenCalledTimes(1);
    resolve(created);
    await waitFor(() => expect(api.createTask).toHaveBeenCalledTimes(1));
  });

  it("retries a network error with the SAME key", async () => {
    vi.mocked(api.createTask).mockRejectedValueOnce(new TypeError("Failed to fetch")).mockResolvedValueOnce(created as never);
    const { user, onCreated } = setup();
    await fill(user);
    await user.click(submitBtn());
    expect(await screen.findByText(RETRY_TEXT)).toBeInTheDocument();
    await waitFor(() => expect(submitBtn()).toBeEnabled());
    await user.click(submitBtn());
    await waitFor(() => expect(onCreated).toHaveBeenCalled());
    const [k1] = vi.mocked(api.createTask).mock.calls[0];
    const [k2] = vi.mocked(api.createTask).mock.calls[1];
    expect(k1).toBe(k2);
    expect(k1).toMatch(/^[0-9a-f-]{36}$/);
  });

  it("retries a 5xx with the same key too", async () => {
    vi.mocked(api.createTask).mockRejectedValueOnce(new ApiError(503, { code: "EXTERNAL_UNAVAILABLE" })).mockResolvedValueOnce(created as never);
    const { user } = setup();
    await fill(user);
    await user.click(submitBtn());
    await screen.findByText(RETRY_TEXT);
    await user.click(submitBtn());
    await waitFor(() => expect(api.createTask).toHaveBeenCalledTimes(2));
    expect(vi.mocked(api.createTask).mock.calls[0][0]).toBe(vi.mocked(api.createTask).mock.calls[1][0]);
  });

  it("uses a new key for the next task after success", async () => {
    vi.mocked(api.createTask).mockResolvedValue(created as never);
    const { user } = setup();
    await fill(user);
    await user.click(submitBtn());
    await waitFor(() => expect(api.createTask).toHaveBeenCalledTimes(1));
    await waitFor(() => expect(submitBtn()).toBeEnabled());
    await user.click(submitBtn());
    await waitFor(() => expect(api.createTask).toHaveBeenCalledTimes(2));
    expect(vi.mocked(api.createTask).mock.calls[0][0]).not.toBe(vi.mocked(api.createTask).mock.calls[1][0]);
  });

  it("shows the spec text on IDEMPOTENCY_KEY_REUSED and offers to reopen with a new key", async () => {
    vi.mocked(api.createTask)
      .mockRejectedValueOnce(new ApiError(422, { code: "IDEMPOTENCY_KEY_REUSED" }))
      .mockResolvedValueOnce(created as never);
    const { user } = setup();
    await fill(user);
    await user.click(submitBtn());
    expect(await screen.findByText(KEY_REUSED_TEXT)).toBeInTheDocument();
    await user.click(screen.getByRole("button", { name: "Открыть форму заново" }));
    await user.click(submitBtn());
    await waitFor(() => expect(api.createTask).toHaveBeenCalledTimes(2));
    expect(vi.mocked(api.createTask).mock.calls[0][0]).not.toBe(vi.mocked(api.createTask).mock.calls[1][0]);
  });

  it("a similar-task hint is shown but never blocks the submit button", async () => {
    vi.mocked(api.findSimilar).mockResolvedValue([
      { taskId: "22222222-2222-4222-8222-222222222222", createdAt: new Date().toISOString(), minutesAgo: 5 },
    ]);
    vi.mocked(api.createTask).mockResolvedValue(created as never);
    const { user, onCreated } = setup();
    await fill(user);
    expect(await screen.findByTestId("similar-hint")).toHaveTextContent("5 мин назад");
    expect(submitBtn()).toBeEnabled();
    await user.click(submitBtn());
    await waitFor(() => expect(onCreated).toHaveBeenCalled());
  });
  it("locks the fields after an unanswered attempt and offers a retry and a restart", async () => {
    vi.mocked(api.createTask).mockRejectedValueOnce(new TypeError("Failed to fetch"));
    const { user } = setup();
    await fill(user);
    await user.click(submitBtn());
    await screen.findByText(RETRY_TEXT);
    expect(screen.getByLabelText("Ссылка")).toBeDisabled();
    expect(screen.getByLabelText("Сумма")).toBeDisabled();
    expect(screen.getByRole("button", { name: "Отправить ещё раз" })).toBeEnabled();
    expect(screen.getByRole("button", { name: "Начать заново" })).toBeInTheDocument();
    expect(screen.getAllByRole("link", { name: "Мои задания" }).length).toBeGreaterThan(0);
  });

  it("«Начать заново» clears the form, uses a NEW key and warns that the first attempt may exist", async () => {
    vi.mocked(api.createTask).mockRejectedValueOnce(new TypeError("Failed to fetch")).mockResolvedValueOnce(created as never);
    const { user } = setup();
    await fill(user);
    await user.click(submitBtn());
    await screen.findByText(RETRY_TEXT);
    await user.click(screen.getByRole("button", { name: "Начать заново" }));
    expect(screen.getByLabelText("Ссылка")).toHaveValue("");
    expect(screen.getByLabelText("Ссылка")).toBeEnabled();
    expect(screen.getByTestId("restart-warning")).toHaveTextContent(RESTART_WARNING);
    expect(within(screen.getByTestId("restart-warning")).getByRole("link", { name: "Мои задания" })).toHaveAttribute("href", "/tasks");
    await fill(user, "REF-002");
    await user.click(submitBtn());
    await waitFor(() => expect(api.createTask).toHaveBeenCalledTimes(2));
    expect(vi.mocked(api.createTask).mock.calls[0][0]).not.toBe(vi.mocked(api.createTask).mock.calls[1][0]);
  });

  it("401 shows the session text and does not offer a retry; fields stay editable", async () => {
    vi.mocked(api.createTask).mockRejectedValueOnce(new ApiError(401, {}));
    const { user } = setup();
    await fill(user);
    await user.click(submitBtn());
    expect(await screen.findByText(SESSION_TEXT)).toBeInTheDocument();
    expect(screen.queryByText(RETRY_TEXT)).toBeNull();
    expect(screen.getByLabelText("Ссылка")).toBeEnabled();
  });

  it("403 shows «Нет доступа»", async () => {
    vi.mocked(api.createTask).mockRejectedValueOnce(new ApiError(403, {}));
    const { user } = setup();
    await fill(user);
    await user.click(submitBtn());
    expect(await screen.findByText(FORBIDDEN_TEXT)).toBeInTheDocument();
    expect(screen.queryByText(RETRY_TEXT)).toBeNull();
  });

  it("409 shows the server message, not the retry text", async () => {
    vi.mocked(api.createTask).mockRejectedValueOnce(new ApiError(409, { detail: "Конфликт на сервере" }));
    const { user } = setup();
    await fill(user);
    await user.click(submitBtn());
    expect(await screen.findByText("Конфликт на сервере")).toBeInTheDocument();
    expect(screen.queryByText(RETRY_TEXT)).toBeNull();
  });

  it("IDEMPOTENCY_KEY_REUSED links to «Мои задания»", async () => {
    vi.mocked(api.createTask).mockRejectedValueOnce(new ApiError(422, { code: "IDEMPOTENCY_KEY_REUSED" }));
    const { user } = setup();
    await fill(user);
    await user.click(submitBtn());
    await screen.findByText(KEY_REUSED_TEXT);
    expect(screen.getByRole("link", { name: "Мои задания" })).toHaveAttribute("href", "/tasks");
  });
});

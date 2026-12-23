import { expect, test, type Browser, type Page } from "@playwright/test";
import { apiAs, fillTask, login, uniqueRef } from "../e2e/helpers";

// H26: screenshots of all 12 screens on a clean compose (CI job `compose`), committed to docs/screenshots and shown in
// the README, so a reviewer can see the UI without running it. Not part of `pnpm e2e`: run with `pnpm screenshots`.
// Emulator faults are global, so the scenarios run one at a time, each photographed before the next one starts.

const OUT = process.env.SCREENSHOTS_DIR ?? "screenshots-out";

async function shot(page: Page, name: string): Promise<void> {
  await page.waitForLoadState("networkidle");
  await page.screenshot({ path: `${OUT}/${name}.png`, fullPage: true });
}

async function pageAs(browser: Browser, baseURL: string | undefined, user: string): Promise<Page> {
  const ctx = await browser.newContext({ baseURL, viewport: { width: 1280, height: 800 }, locale: "ru-RU" });
  const page = await ctx.newPage();
  await login(page, user);
  return page;
}

test("screenshots of the 12 screens", async ({ browser, playwright, baseURL }) => {
  test.setTimeout(300_000);
  const apiCtx = await playwright.request.newContext({ baseURL });
  const op = await apiAs(apiCtx, "operator1");
  const run = async (scenario: string): Promise<string | null> => {
    const r = await op.post(`/api/demo/scenarios/${scenario}/run`);
    expect(r.status(), `${scenario} answered ${r.status()}`).toBe(200);
    return ((await r.json()) as { taskId: string | null }).taskId;
  };

  try {
    // 01 Вход
    const anon = await (await browser.newContext({ baseURL, viewport: { width: 1280, height: 800 } })).newPage();
    await anon.goto("/login");
    await shot(anon, "01-login");

    // 02 Новое задание: the similar-task hint does not block the submit button (D01)
    const ini = await pageAs(browser, baseURL, "initiator1");
    const ref = uniqueRef("SHOT");
    await ini.goto("/tasks/new");
    await fillTask(ini, ref);
    await ini.getByRole("button", { name: "Отправить" }).click();
    await expect(ini).toHaveURL(/\/tasks\/[0-9a-f-]{36}$/);
    await ini.goto("/tasks/new");
    await fillTask(ini, ref);
    await expect(ini.getByTestId("similar-hint")).toBeVisible();
    await shot(ini, "02-new-task-similar-hint");

    // 03 Мои задания: a rejected task → «Нужно ваше действие: N» in the header (D01)
    const rejected = await run("REJECTED");
    await ini.goto(`/tasks/${rejected}`);
    await expect(ini.getByTestId("status-badge")).toHaveAttribute("data-code", "ACTION_REQUIRED", { timeout: 30_000 });
    await ini.goto("/tasks");
    await shot(ini, "03-my-tasks");

    // 04 Карточка инициатора: «Принято внешней системой», not green, with the hint (D02)
    const delayed = await run("DELAYED_RESULT");
    await ini.goto(`/tasks/${delayed}`);
    await expect(ini.getByTestId("status-badge")).toHaveAttribute("data-code", "ACCEPTED_BY_EXTERNAL", { timeout: 30_000 });
    await expect(ini.getByTestId("status-hint")).toBeVisible();
    await shot(ini, "04-initiator-card-accepted");

    // 06b the manual close dialog (D06), on a task whose execution takes two minutes: the delayed task above may already be
    // completed by its 15 s result, and then the button is gone (final review of PR9)
    const slow = await run("RESULT_AFTER_MANUAL_CLOSE");
    const opPage = await pageAs(browser, baseURL, "operator1");
    await opPage.goto(`/operator/tasks/${slow}`);
    await opPage.getByRole("button", { name: "Закрыть вручную" }).click({ timeout: 20_000 });
    await expect(opPage.getByRole("dialog", { name: "Закрыть вручную" })).toBeVisible();
    await opPage.screenshot({ path: `${OUT}/06b-manual-close-dialog.png`, fullPage: true });
    await opPage.getByRole("dialog", { name: "Закрыть вручную" }).getByRole("button", { name: "Отмена" }).click();

    // 06 Карточка оператора: lost response → unknown outcome, then a status check; operationKey and attemptId (D03, D04)
    const lost = await run("LOST_RESPONSE");
    await opPage.goto(`/operator/tasks/${lost}`);
    await expect(opPage.getByTestId("operation-key")).toBeVisible();
    await expect(opPage.getByText("Выполнено").first()).toBeVisible({ timeout: 90_000 });
    // the submit answer is lost: wait until the attempt is no longer in flight (read timeout), so its outcome is on the shot
    // the outcome cell shows the Russian name with the code in small text, so match the code as a substring (H28)
    await expect(opPage.getByRole("cell", { name: /IN_FLIGHT/ })).toHaveCount(0, { timeout: 60_000 });
    await shot(opPage, "06-operator-card");

    // 07 Карантин: an unparseable message, answered 2xx and kept for the operator (D05)
    // the seed already has quarantined messages: wait until the one of this scenario is there, not just any
    const quarantined = async () => (await (await op.get("/api/operator/quarantine")).json()).totalElements as number;
    const before = await quarantined();
    await run("GARBAGE_MESSAGE");
    await expect.poll(quarantined, { timeout: 60_000 }).toBeGreaterThan(before);
    await opPage.goto("/operator/quarantine");
    await expect(opPage.getByText("не разобрать").first()).toBeVisible({ timeout: 60_000 });
    await shot(opPage, "07-quarantine");
    await op.post("/api/demo/faults/reset");

    // 05 Очередь проблем, 08 Сверка, 09 Реестр, 12 Демо-сценарии
    await opPage.goto("/operator/queue");
    await shot(opPage, "05-problem-queue");
    // H30: a reconciliation is a background run (202); the shot waits until it has completed
    expect((await op.post("/api/reconciliation/runs", {})).status()).toBe(202);
    await expect.poll(async () => (await (await op.get("/api/reconciliation/runs/latest")).json()).currentAttempt, { timeout: 120_000 }).toBeNull();
    await opPage.goto("/reconciliation");
    await shot(opPage, "08-reconciliation");
    await opPage.goto("/registry");
    await shot(opPage, "09-registry");
    await opPage.goto("/demo");
    await shot(opPage, "12-demo-scenarios");

    // 10 Отчёт о выполнении, 11 Журнал аудита (руководитель, только чтение)
    const sup = await pageAs(browser, baseURL, "supervisor1");
    await sup.goto("/reports/completion");
    await shot(sup, "10-completion-report");
    await sup.goto("/audit");
    await shot(sup, "11-audit-log");
  } finally {
    await op.post("/api/demo/faults/reset");
    await apiCtx.dispose();
  }
});

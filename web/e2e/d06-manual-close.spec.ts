import { expect, test } from "@playwright/test";
import { apiAs, login } from "./helpers";

// D06: the manual close dialog explains that this is NOT "Считать выполненным".
test("D06: manual close dialog says it is not «Считать выполненным»", async ({ browser, playwright, baseURL }) => {
  // The task is made by the RESULT_AFTER_MANUAL_CLOSE scenario: it is held in ACCEPTED, so the button is there
  // whatever ran before this test. The scenario is reset afterwards.
  const apiCtx = await playwright.request.newContext({ baseURL });
  const api = await apiAs(apiCtx, "operator1");
  const octx = await browser.newContext({ baseURL });
  try {
    const run = await api.post("/api/demo/scenarios/RESULT_AFTER_MANUAL_CLOSE/run");
    expect(run.status(), `RESULT_AFTER_MANUAL_CLOSE run answered ${run.status()}`).toBe(200);
    const taskId = ((await run.json()) as { taskId: string }).taskId;
    expect(taskId).toBeTruthy();

    const op = await octx.newPage();
    await login(op, "operator1");
    await op.goto(`/operator/tasks/${taskId}`);
    await expect(op.getByTestId("operation-key")).toBeVisible();
    await expect(op.getByTestId("demo-marker")).toBeVisible();
    await op.getByRole("button", { name: "Закрыть вручную" }).click({ timeout: 20_000 });
    const dialog = op.getByRole("dialog", { name: "Закрыть вручную" });
    await expect(dialog).toContainText('Это не "Считать выполненным"');
    // the reason is required
    const confirm = dialog.getByRole("button", { name: "Закрыть вручную" });
    await expect(confirm).toBeDisabled();
    await dialog.getByLabel("Причина").fill("e2e: проверка диалога");
    await expect(confirm).toBeEnabled();
    await dialog.getByRole("button", { name: "Отмена" }).click();
    await expect(dialog).toBeHidden();
  } finally {
    await api.post("/api/demo/faults/reset");
    await octx.close();
    await apiCtx.dispose();
  }
});

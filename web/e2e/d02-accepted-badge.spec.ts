import { expect, test } from "@playwright/test";
import { apiAs, fillTask, login, uniqueRef } from "./helpers";

// D02: "accepted by the external system" is not "completed": not green, no word "Выполнено", with a hint.
test("D02: accepted badge is not green, has no «Выполнено» and shows the hint", async ({ page, playwright, baseURL }) => {
  await login(page, "initiator1");
  const opCtx = await playwright.request.newContext({ baseURL });
  const op = await apiAs(opCtx, "operator1");
  try {
    if (process.env.E2E_NO_DEMO === "1") {
      // explicit opt-out for an environment without the demo API: catch the task in ACCEPTED before the result arrives
      await page.goto("/tasks/new");
      await fillTask(page, uniqueRef("E2E-ACC"));
      await page.getByRole("button", { name: "Отправить" }).click();
      await expect(page).toHaveURL(/\/tasks\/[0-9a-f-]{36}$/);
    } else {
      // The ready-made DELAYED_RESULT scenario holds the result back. No silent fallback: a broken demo API fails the test.
      const run = await op.post("/api/demo/scenarios/DELAYED_RESULT/run");
      expect(run.status(), `DELAYED_RESULT run answered ${run.status()}`).toBe(200);
      const taskId = ((await run.json()) as { taskId: string | null }).taskId;
      expect(taskId).toBeTruthy();
      await page.goto(`/tasks/${taskId}`);
    }

    const badge = page.getByTestId("status-badge");
    await expect(badge).toHaveAttribute("data-code", "ACCEPTED_BY_EXTERNAL", { timeout: 20_000 });
    await expect(badge).toHaveText("Принято внешней системой");
    await expect(badge).not.toContainText("Выполнено");
    await expect(badge).not.toHaveClass(/badge-success/);
    const bg = await badge.evaluate((el) => getComputedStyle(el).backgroundColor);
    const [r, g, b] = bg.match(/\d+/g)!.map(Number);
    expect(g > r && g > b, `badge colour ${bg} must not be green`).toBeFalsy();
    const hint = page.getByTestId("status-hint");
    await expect(hint).toBeVisible();
    await expect(hint).toContainText("ждём результат");
  } finally {
    // leave the emulator clean for whatever runs next
    if (process.env.E2E_NO_DEMO !== "1") await op.post("/api/demo/faults/reset");
    await opCtx.dispose();
  }
});

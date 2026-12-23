import { expect, test } from "@playwright/test";
import { fillTask, login, uniqueRef } from "./helpers";

// D01: the "similar task" hint is soft: it never blocks the submit button.
test("D01: similar-task hint appears and does not block submit", async ({ page }) => {
  const ref = uniqueRef("E2E-SIM");
  await login(page, "initiator1");

  await page.goto("/tasks/new");
  await fillTask(page, ref);
  await page.getByRole("button", { name: "Отправить" }).click();
  await expect(page).toHaveURL(/\/tasks\/[0-9a-f-]{36}$/);

  // same content again: hint is shown, the button stays enabled, submit works
  await page.goto("/tasks/new");
  await fillTask(page, ref);
  const hint = page.getByTestId("similar-hint");
  await expect(hint).toContainText("Похожее задание создано");
  const submit = page.getByRole("button", { name: "Отправить" });
  await expect(submit).toBeEnabled();
  await submit.click();
  await expect(page).toHaveURL(/\/tasks\/[0-9a-f-]{36}$/);
  await expect(page.getByTestId("status-badge")).toBeVisible();
});

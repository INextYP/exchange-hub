import { expect, test } from "@playwright/test";
import { login } from "./helpers";

// D07: roles are separated: the initiator has no operator menu items and no access by direct link.
test("D07: initiator sees no operator menu and gets «Нет доступа» by direct link", async ({ page }) => {
  await login(page, "initiator1");
  const nav = page.getByRole("navigation", { name: "Меню" });
  await expect(nav).toContainText("Мои задания");
  for (const item of ["Очередь проблем", "Карантин", "Сверка", "Реестр", "Демо-сценарии", "Журнал аудита"]) {
    await expect(nav).not.toContainText(item);
  }
  await page.goto("/operator/queue");
  await expect(page.getByRole("heading", { name: "Нет доступа" })).toBeVisible();
  await page.goto("/operator/quarantine");
  await expect(page.getByRole("heading", { name: "Нет доступа" })).toBeVisible();
});

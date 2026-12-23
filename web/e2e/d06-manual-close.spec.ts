import { expect, test } from "@playwright/test";
import { fillTask, login, uniqueRef } from "./helpers";

// D06: the manual close dialog explains that this is NOT "Считать выполненным".
test("D06: manual close dialog says it is not «Считать выполненным»", async ({ browser, baseURL }) => {
  // an initiator creates a task through the UI
  const ictx = await browser.newContext({ baseURL });
  const ip = await ictx.newPage();
  await login(ip, "initiator1");
  await ip.goto("/tasks/new");
  await fillTask(ip, uniqueRef("E2E-CLOSE"));
  await ip.getByRole("button", { name: "Отправить" }).click();
  await expect(ip).toHaveURL(/\/tasks\/[0-9a-f-]{36}$/);
  const taskId = ip.url().split("/").pop()!;
  await ictx.close();

  // the operator opens the card and the dialog
  const octx = await browser.newContext({ baseURL });
  const op = await octx.newPage();
  await login(op, "operator1");
  await op.goto(`/operator/tasks/${taskId}`);
  await expect(op.getByTestId("operation-key")).toBeVisible();
  await op.getByRole("button", { name: "Закрыть вручную" }).click();
  const dialog = op.getByRole("dialog", { name: "Закрыть вручную" });
  await expect(dialog).toContainText('Это не "Считать выполненным"');
  // the reason is required
  const confirm = dialog.getByRole("button", { name: "Закрыть вручную" });
  await expect(confirm).toBeDisabled();
  await dialog.getByLabel("Причина").fill("e2e: проверка диалога");
  await expect(confirm).toBeEnabled();
  await dialog.getByRole("button", { name: "Отмена" }).click();
  await expect(dialog).toBeHidden();
  await octx.close();
});


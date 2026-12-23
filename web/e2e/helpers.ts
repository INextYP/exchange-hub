import { expect, type APIRequestContext, type Page } from "@playwright/test";

export async function login(page: Page, username: string): Promise<void> {
  await page.goto("/login");
  await page.getByRole("textbox", { name: "Логин" }).fill(username);
  await page.getByLabel("Пароль").fill(`demo-${username}`);
  await page.getByRole("button", { name: "Войти" }).click();
  await expect(page.getByRole("button", { name: "Выйти" })).toBeVisible();
}

export function uniqueRef(prefix: string): string {
  return `${prefix}-${Date.now().toString(36)}${Math.floor(Math.random() * 1000)}`;
}

export async function fillTask(page: Page, reference: string): Promise<void> {
  await page.getByLabel("Ссылка").fill(reference);
}

/** Authenticated API context with CSRF, for test setup only. */
export async function apiAs(request: APIRequestContext, username: string) {
  await request.get("/api/auth/csrf");
  const token = async () => (await request.storageState()).cookies.find((c) => c.name === "XSRF-TOKEN")?.value ?? "";
  const res = await request.post("/api/auth/login", {
    data: { username, password: `demo-${username}` },
    headers: { "X-XSRF-TOKEN": await token() },
  });
  expect(res.ok()).toBeTruthy();
  return {
    post: async (url: string, data?: unknown, headers: Record<string, string> = {}) =>
      request.post(url, { data, headers: { "X-XSRF-TOKEN": await token(), ...headers } }),
    get: (url: string) => request.get(url),
  };
}

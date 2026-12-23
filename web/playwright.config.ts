import { defineConfig } from "@playwright/test";

export default defineConfig({
  testDir: "./e2e",
  timeout: 60_000,
  retries: 0,
  workers: 1,
  // The CI artifact is web/playwright-report/: the HTML report and the traces both live under it.
  reporter: [["list"], ["html", { open: "never", outputFolder: "playwright-report/html" }]],
  outputDir: "playwright-report/test-results",
  use: {
    baseURL: process.env.E2E_BASE_URL ?? "http://localhost:5173",
    trace: "retain-on-failure",
  },
});

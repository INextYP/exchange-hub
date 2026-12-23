import { defineConfig } from "@playwright/test";

// H26: screenshots of the 12 screens (`pnpm screenshots`), separate from the e2e checks (`pnpm e2e`).
export default defineConfig({
  testDir: "./screenshots",
  timeout: 300_000,
  retries: 0,
  workers: 1,
  reporter: [["list"]],
  outputDir: "playwright-report/screens-results",
  use: {
    baseURL: process.env.E2E_BASE_URL ?? "http://localhost:5173",
    trace: "retain-on-failure",
  },
});

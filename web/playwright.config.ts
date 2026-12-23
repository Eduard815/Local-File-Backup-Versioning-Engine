import { defineConfig } from "@playwright/test";
export default defineConfig({
  testDir: "./e2e",
  workers: 1,
  timeout: 180000,
  reporter: "list",
  use: {
    actionTimeout: 15000,
    headless: true,
    launchOptions: {
      executablePath: process.env.BROWSER_EXE || undefined,
    },
    viewport: { width: 1366, height: 850 },
  },
});

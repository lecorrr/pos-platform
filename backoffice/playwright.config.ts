import { defineConfig } from "@playwright/test";

/** Runs against a stack that is up and has a merchant with some sales: see ci/e2e.sh. */
export default defineConfig({
  testDir: "e2e",
  fullyParallel: true,
  forbidOnly: true,
  reporter: [["list"], ["junit", { outputFile: "test-results/e2e.xml" }]],
  expect: { timeout: 10_000 },
  use: {
    baseURL: process.env.POS_ADDRESS ?? "http://pos.localhost:4566",
    timezoneId: "Europe/Kyiv",
    trace: "retain-on-failure",
    // Without it Playwright takes its own, which its image brings along.
    launchOptions: { executablePath: process.env.POS_BROWSER },
  },
});

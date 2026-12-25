import react from "@vitejs/plugin-react";
import { defineConfig } from "vitest/config";

export default defineConfig({
  plugins: [react()],
  build: {
    // The browser only runs and shows what comes as a file of its own, see the policy in infra/modules/office.
    assetsInlineLimit: 0,
  },
  server: {
    // "npm run dev" has a page of its own, and the API of the local stack. The emulator tells its sites apart by their
    // names, and not every machine can look those up.
    proxy: { "/api": { target: "http://127.0.0.1:4566", headers: { host: "pos.localhost:4566" } } },
  },
  test: {
    include: ["src/**/*.test.ts"],
    reporters: ["default", ["junit", { outputFile: "test-results/unit.xml" }]],
  },
});

import react from "@vitejs/plugin-react";
import { defineConfig } from "vitest/config";

export default defineConfig({
  plugins: [react()],
  build: {
    // The browser only runs and shows what comes as a file of its own, see the policy in infra/modules/office.
    assetsInlineLimit: 0,
  },
  server: {
    // "npm run dev" has a page of its own, and the API of this machine.
    proxy: { "/api": "http://localhost:8080" },
  },
  test: {
    include: ["src/**/*.test.ts"],
    reporters: ["default", ["junit", { outputFile: "test-results/unit.xml" }]],
  },
});

import react from "@vitejs/plugin-react";
import { defineConfig } from "vitest/config";

export default defineConfig({
  plugins: [react()],
  server: {
    // "npm run dev" has a page of its own, and the API of this machine.
    proxy: { "/api": "http://localhost:8080" },
  },
  test: {
    include: ["src/**/*.test.ts"],
    reporters: ["default", ["junit", { outputFile: "test-results/unit.xml" }]],
  },
});

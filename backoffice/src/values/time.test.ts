import { expect, test } from "vitest";
import { formatTime } from "./time";

test("times are those of the shop", () => {
  expect(formatTime("2026-12-24T03:30:00Z", "America/New_York")).toMatch(/^Dec 23, 2026, 10:30\sPM EST$/);
});

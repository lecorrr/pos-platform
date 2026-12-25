import { expect, test } from "vitest";
import { addDays, daysIn, formatDay, formatTime, isDay, lastDays, lastMonth, periodBefore, today } from "./time";

test("a period has both of its ends", () => {
  expect(daysIn({ from: "2026-02-27", to: "2026-03-01" })).toEqual(["2026-02-27", "2026-02-28", "2026-03-01"]);
  expect(lastDays(7, "2026-03-01")).toEqual({ from: "2026-02-23", to: "2026-03-01" });
  expect(daysIn({ from: "2026-03-02", to: "2026-03-01" })).toEqual([]);
});

test("the days are whole when the clocks change", () => {
  expect(addDays("2026-03-08", 1)).toBe("2026-03-09");
  expect(addDays("2026-11-01", 1)).toBe("2026-11-02");
});

test("the period before is as long and ends the day before", () => {
  expect(periodBefore({ from: "2026-03-01", to: "2026-03-07" })).toEqual({ from: "2026-02-22", to: "2026-02-28" });
});

test("last month is a whole month, in January too", () => {
  expect(lastMonth("2026-03-31")).toEqual({ from: "2026-02-01", to: "2026-02-28" });
  expect(lastMonth("2027-01-05")).toEqual({ from: "2026-12-01", to: "2026-12-31" });
});

test("today is the latest day that has begun in one of the shops", () => {
  const now = new Date("2026-12-24T03:00:00Z");

  expect(today(["America/New_York", "America/Los_Angeles"], now)).toBe("2026-12-23");
  expect(today(["America/New_York", "Asia/Tokyo"], now)).toBe("2026-12-24");
  expect(today([], now)).toBe("2026-12-24");
});

test("times are those of the shop", () => {
  expect(formatTime("2026-12-24T03:30:00Z", "America/New_York")).toMatch(/^Dec 23, 2026, 10:30\sPM EST$/);
  expect(formatDay("2026-12-24")).toBe("Dec 24, 2026");
});

test("an address may contain anything instead of a day", () => {
  expect(["2026-12-24", "2026-13-24", "24.12.2026", "", null].map(isDay)).toEqual([true, false, false, false, false]);
});

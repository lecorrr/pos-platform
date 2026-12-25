import { expect, test } from "vitest";
import type { DailySales } from "../api/office";
import { daysIn } from "../values/time";
import { columnsOf, ticksFor } from "./scale";

const row = (day: string, netCents: number, refundNetCents = 0): DailySales => ({
  day,
  sales: 1,
  netCents,
  taxCents: 0,
  refundNetCents,
  refundTaxCents: 0,
  cashCents: 0,
  cardCents: 0,
});

test("a day without sales is a column too", () => {
  const rows = [row("2026-12-01", 1000, 200), row("2026-12-03", 0, 500)];

  const columns = columnsOf(rows, { from: "2026-12-01", to: "2026-12-04" });

  expect(columns.map(({ from, netCents, sales }) => [from, netCents, sales])).toEqual([
    ["2026-12-01", 800, 1],
    ["2026-12-02", 0, 0],
    ["2026-12-03", -500, 1],
    ["2026-12-04", 0, 0],
  ]);
});

test("a year is shown in weeks, and nothing gets lost at its ends", () => {
  const year = { from: "2026-01-01", to: "2026-12-31" };

  const columns = columnsOf(
    daysIn(year).map((day) => row(day, 100)),
    year,
  );

  expect(columns).toHaveLength(53);
  expect(columns[0]).toMatchObject({ from: "2026-01-01", to: "2026-01-04", netCents: 400 });
  expect(columns[1]).toMatchObject({ from: "2026-01-05", to: "2026-01-11", netCents: 700 });
  expect(columns.reduce((sum, column) => sum + column.sales, 0)).toBe(365);
});

test.each([
  [[], [0, 100]],
  [[120], [0, 100, 200]],
  [
    [123_456, 90_000],
    [0, 50_000, 100_000, 150_000],
  ],
  [
    [30_000, -8_000],
    [-10_000, 0, 10_000, 20_000, 30_000],
  ],
])("the axis for %j is %j", (values, ticks) => {
  expect(ticksFor(values)).toEqual(ticks);
});

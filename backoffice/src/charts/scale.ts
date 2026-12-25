import type { DailySales } from "../api/office";
import { addDays, type Day, daysIn, type Period } from "../values/time";

/** What one column of the chart stands for: a day, or a week when there would be too many days to tell apart. */
export type Column = Period & { netCents: number; refundCents: number; sales: number };

const MAX_DAYS = 92;

export const isPerWeek = (period: Period) => daysIn(period).length > MAX_DAYS;

/** The API leaves out days without sales. The chart must not: a closed day is a gap that means something. */
export function columnsOf(rows: DailySales[], period: Period): Column[] {
  const byDay = new Map(rows.map((row) => [row.day, row]));
  const columns = new Map<Day, Column>();
  for (const day of daysIn(period)) {
    const key = isPerWeek(period) ? mondayOf(day) : day;
    const column = columns.get(key) ?? { from: day, to: day, netCents: 0, refundCents: 0, sales: 0 };
    const row = byDay.get(day);
    columns.set(key, {
      from: column.from,
      to: day,
      netCents: column.netCents + (row ? row.netCents - row.refundNetCents : 0),
      refundCents: column.refundCents + (row?.refundNetCents ?? 0),
      sales: column.sales + (row?.sales ?? 0),
    });
  }
  return [...columns.values()];
}

const mondayOf = (day: Day) => addDays(day, -((new Date(day).getUTCDay() + 6) % 7));

/** Round amounts from the lowest to the highest value, zero included. A dollar is the smallest step. */
export function ticksFor(cents: number[]): number[] {
  const lowest = Math.min(0, ...cents);
  const highest = Math.max(0, ...cents);
  const step = roundStep(Math.max((highest - lowest) / 4, 100));
  const first = Math.floor(lowest / step);
  const last = Math.max(Math.ceil(highest / step), first + 1);
  return Array.from({ length: last - first + 1 }, (_, index) => (first + index) * step);
}

function roundStep(atLeast: number): number {
  const power = 10 ** Math.floor(Math.log10(atLeast));
  return power * ([1, 2, 5].find((factor) => factor * power >= atLeast) ?? 10);
}

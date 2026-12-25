import { expect, test } from "vitest";
import { formatCents, formatRate, formatRoundly, parseCents, parseRate } from "./money";

test.each([
  ["4.35", 435],
  ["$4.5", 450],
  ["0.07", 7],
  ["1000000", 100_000_000],
])("%s is %i cents", (text, cents) => {
  expect(parseCents(text)).toBe(cents);
});

test.each(["", "4,35", "-1", "1.005", "a", "1 "])("'%s' is no amount", (text) => {
  expect(() => parseCents(text)).toThrow();
});

test.each([
  ["8.875%", 88_750],
  ["4", 40_000],
  ["100", 1_000_000],
  ["0.0001", 1],
])("%s is a rate of %i millionths", (text, millionths) => {
  expect(parseRate(text)).toBe(millionths);
});

test("what is shown can be typed in again", () => {
  for (const rate of [1, 40_000, 88_750, 333_333]) expect(parseRate(formatRate(rate))).toBe(rate);
  for (const cents of [0, 5, 435, 99_999]) expect(parseCents(formatCents(cents).replace(",", ""))).toBe(cents);
});

test("an axis has short amounts", () => {
  expect([0, 50_000, 999_900, 1_000_000, 1_250_000, -50_000].map(formatRoundly)).toEqual([
    "$0",
    "$500",
    "$9,999",
    "$10K",
    "$12.5K",
    "-$500",
  ]);
});

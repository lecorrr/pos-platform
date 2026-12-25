import { expect, test } from "vitest";
import { formatRate, parseRate } from "./money";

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
});

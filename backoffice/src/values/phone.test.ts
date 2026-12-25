import { expect, test } from "vitest";
import { parsePhone } from "./phone";

test.each(["2125550123", "(212) 555-0123", "+1 212 555 0123", "1-212-555-0123"])("%s is a number", (text) => {
  expect(parsePhone(text)).toBe("+12125550123");
});

test.each(["", "555-0123", "+380441234567", "0125550123", "21255501234"])("'%s' is not", (text) => {
  expect(() => parsePhone(text)).toThrow("ten digits");
});

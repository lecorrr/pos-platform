/** Amounts are whole cents and rates are millionths, as in the API. Only here do they become text and back. */

const dollars = new Intl.NumberFormat("en-US", { style: "currency", currency: "USD" });
const compactDollars = new Intl.NumberFormat("en-US", {
  style: "currency",
  currency: "USD",
  notation: "compact",
  maximumFractionDigits: 1,
  trailingZeroDisplay: "stripIfInteger",
});
const percent = new Intl.NumberFormat("en-US", { style: "percent", maximumFractionDigits: 4 });

export const formatCents = (cents: number) => dollars.format(cents / 100);

/** For an axis, where there is no room for cents. */
export const formatRoundly = (cents: number) =>
  Math.abs(cents) < 1_000_000 ? dollars.format(cents / 100).replace(".00", "") : compactDollars.format(cents / 100);

export const formatRate = (millionths: number) => percent.format(millionths / 1_000_000);

/** What a field for an amount or a rate accepts, for its attribute "pattern". */
export const CENTS = String.raw`\$?\d{1,7}(\.\d{1,2})?`;
export const RATE = String.raw`\d{1,3}(\.\d{1,4})?%?`;

/** "$4.5" is 450. Digit by digit, because 4.35 * 100 is not 435 in floating point. */
export const parseCents = (text: string) => shifted(text, CENTS, 2);

/** "8.875%" is 88750. */
export const parseRate = (text: string) => shifted(text, RATE, 4);

function shifted(text: string, pattern: string, places: number): number {
  if (!new RegExp(`^${pattern}$`).test(text)) throw new Error(`Not a number that fits here: ${text}`);
  const [whole = "", fraction = ""] = text.replace(/[$%]/g, "").split(".");
  return Number(whole + fraction.padEnd(places, "0"));
}

/** Amounts are whole cents and rates are millionths, as in the API. Only here do they become text and back. */

const percent = new Intl.NumberFormat("en-US", { style: "percent", maximumFractionDigits: 4 });

export const formatRate = (millionths: number) => percent.format(millionths / 1_000_000);

/** What a field for an amount or a rate accepts, for its attribute "pattern". */
export const RATE = String.raw`\d{1,3}(\.\d{1,4})?%?`;

/** "8.875%" is 88750. */
export const parseRate = (text: string) => shifted(text, RATE, 4);

function shifted(text: string, pattern: string, places: number): number {
  if (!new RegExp(`^${pattern}$`).test(text)) throw new Error(`Not a number that fits here: ${text}`);
  const [whole = "", fraction = ""] = text.replace(/[$%]/g, "").split(".");
  return Number(whole + fraction.padEnd(places, "0"));
}

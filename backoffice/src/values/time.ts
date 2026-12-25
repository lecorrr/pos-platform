/** Days are text such as 2026-12-23, as in the API. A shop has its own time zone, and its day starts and ends there. */

export type Day = string;
export type Period = { from: Day; to: Day };

const MILLIS_PER_DAY = 86_400_000;

const isoDay = (millis: number): Day => new Date(millis).toISOString().slice(0, 10);

export const addDays = (day: Day, days: number): Day => isoDay(Date.parse(day) + days * MILLIS_PER_DAY);

export const isDay = (text: string | null): text is Day =>
  text !== null && /^\d{4}-\d\d-\d\d$/.test(text) && !Number.isNaN(Date.parse(text));

export const daysIn = ({ from, to }: Period): Day[] => {
  const count = (Date.parse(to) - Date.parse(from)) / MILLIS_PER_DAY + 1;
  return Array.from({ length: Math.max(count, 0) }, (_, index) => addDays(from, index));
};

/** The latest day that has begun in any of the zones: whoever sits further west does not lose the sales of today. */
export function today(zones: string[], now = new Date()): Day {
  const days = zones.map((timeZone) => new Intl.DateTimeFormat("en-CA", { timeZone }).format(now));
  return days.sort().at(-1) ?? isoDay(now.getTime());
}

export const lastDays = (count: number, until: Day): Period => ({ from: addDays(until, 1 - count), to: until });

/** The month before, because that is what a tax return is about. */
export function lastMonth(until: Day): Period {
  const to = addDays(`${until.slice(0, 7)}-01`, -1);
  return { from: `${to.slice(0, 7)}-01`, to };
}

/** The same number of days right before. */
export const periodBefore = (period: Period): Period => lastDays(daysIn(period).length, addDays(period.from, -1));

export const formatDay = (day: Day, style: Intl.DateTimeFormatOptions = { dateStyle: "medium" }) =>
  new Intl.DateTimeFormat("en-US", { ...style, timeZone: "UTC" }).format(new Date(day));

export const formatPeriod = ({ from, to }: Period) =>
  new Intl.DateTimeFormat("en-US", { dateStyle: "medium", timeZone: "UTC" }).formatRange(new Date(from), new Date(to));

/** On the clock of the shop, and with its zone: in a list of shops in several zones the times look mixed up without. */
export const formatTime = (instant: string, timeZone: string | undefined) =>
  new Intl.DateTimeFormat("en-US", {
    year: "numeric",
    month: "short",
    day: "numeric",
    hour: "numeric",
    minute: "2-digit",
    timeZoneName: "short",
    timeZone,
  }).format(new Date(instant));

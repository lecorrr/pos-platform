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

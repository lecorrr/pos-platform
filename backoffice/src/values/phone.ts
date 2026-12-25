/** "(212) 555-0123" is +12125550123. The numbers of the shops are American ones. */
export function parsePhone(text: string): string {
  const digits = text.replace(/[^\d+]/g, "").replace(/^\+?1(?=\d{10}$)/, "");
  if (!/^[2-9]\d{9}$/.test(digits)) throw new Error("That is no American phone number. It has ten digits.");
  return `+1${digits}`;
}

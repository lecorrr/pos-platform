import { useSearchParams } from "react-router";
import { usePlaces } from "../api/queries";
import { type Day, isDay, lastDays, lastMonth, type Period, today } from "../values/time";

type Preset = { name: string; period: (until: Day) => Period };

const presets: Preset[] = [
  { name: "Last 7 days", period: (until) => lastDays(7, until) },
  { name: "Last 30 days", period: (until) => lastDays(30, until) },
  { name: "Last 90 days", period: (until) => lastDays(90, until) },
  { name: "Last month", period: lastMonth },
];

/** The filters are in the address, so a view can be sent to somebody, and "back" goes back to the one before. */
export function useFilters(usual: (until: Day) => Period = (until) => lastDays(30, until)) {
  const [params, setParams] = useSearchParams();
  const { timeZones } = usePlaces();
  const until = today(timeZones);
  const from = params.get("from");
  const to = params.get("to");
  const period = isDay(from) && isDay(to) ? { from, to } : usual(until);
  const storeId = params.get("storeId") ?? undefined;

  const change = (changes: Record<string, string>) =>
    setParams((before) => {
      const after = new URLSearchParams({ ...Object.fromEntries(before), ...changes });
      for (const [name, value] of Object.entries(changes)) if (value === "") after.delete(name);
      return after;
    });
  return { period, storeId, until, change, query: { ...period, storeId } };
}

type FiltersProps = { filters: ReturnType<typeof useFilters>; hasPeriod?: boolean };

export function Filters({ filters: { period, storeId, until, change }, hasPeriod = true }: FiltersProps) {
  const { stores } = usePlaces();
  const preset = presets.find((each) => {
    const { from, to } = each.period(until);
    return from === period.from && to === period.to;
  });
  return (
    <div className="filters">
      {hasPeriod && (
        <>
          <label>
            <span>Period</span>
            <select
              value={preset?.name ?? ""}
              onChange={(event) => {
                const chosen = presets.find((each) => each.name === event.target.value);
                if (chosen) change(chosen.period(until));
              }}
            >
              {!preset && <option value="">Other days</option>}
              {presets.map(({ name }) => (
                <option key={name}>{name}</option>
              ))}
            </select>
          </label>
          <label>
            <span>From</span>
            <input
              type="date"
              value={period.from}
              max={period.to}
              onChange={({ target }) => isDay(target.value) && change({ ...period, from: target.value })}
            />
          </label>
          <label>
            <span>To</span>
            <input
              type="date"
              value={period.to}
              min={period.from}
              onChange={({ target }) => isDay(target.value) && change({ ...period, to: target.value })}
            />
          </label>
        </>
      )}
      <label>
        <span>Store</span>
        <select value={storeId ?? ""} onChange={(event) => change({ storeId: event.target.value })}>
          <option value="">All stores</option>
          {stores.map((store) => (
            <option key={store.storeId} value={store.storeId}>
              {store.name}
            </option>
          ))}
        </select>
      </label>
    </div>
  );
}

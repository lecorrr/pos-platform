import { type CSSProperties, type KeyboardEvent, type PointerEvent, useState } from "react";
import type { DailySales } from "../api/office";
import { Table } from "../ui/Table";
import { formatCents, formatRoundly } from "../values/money";
import { formatDay, formatPeriod, type Period } from "../values/time";
import { type Column, columnsOf, isPerWeek, ticksFor } from "./scale";

const nameOf = (column: Column) => (column.from === column.to ? formatDay(column.from) : formatPeriod(column));

const shortly: Intl.DateTimeFormatOptions = { month: "short", day: "numeric" };

/** Net sales over time. Every value is also in the table below, for whoever cannot or does not want to point at it. */
export function SalesChart({ rows, period }: { rows: DailySales[]; period: Period }) {
  const [chosen, setChosen] = useState<number>();
  const columns = columnsOf(rows, period);
  const ticks = ticksFor(columns.map((column) => column.netCents));
  const bottom = ticks[0] ?? 0;
  const height = (ticks.at(-1) ?? 1) - bottom;
  const share = (cents: number) => `${(100 * cents) / height}%`;
  const highest = columns.reduce(
    (best, { netCents }, index) => (netCents > (columns[best]?.netCents ?? 0) ? index : best),
    0,
  );
  const column = chosen === undefined ? undefined : columns[chosen];
  const what = `Net sales per ${isPerWeek(period) ? "week" : "day"}`;

  const point = (event: PointerEvent) => {
    const { left, width } = event.currentTarget.getBoundingClientRect();
    const index = Math.floor(((event.clientX - left) / width) * columns.length);
    setChosen(Math.min(Math.max(index, 0), columns.length - 1));
  };
  const step = (event: KeyboardEvent) => {
    const from = chosen ?? columns.length;
    const target = { ArrowLeft: from - 1, ArrowRight: from + 1, Home: 0, End: columns.length - 1 }[event.key];
    if (event.key === "Escape") setChosen(undefined);
    if (target === undefined) return;
    event.preventDefault();
    setChosen(Math.min(Math.max(target, 0), columns.length - 1));
  };

  return (
    <figure className="chart">
      <figcaption>{what}</figcaption>
      <div className="plot">
        {ticks.map((tick) => (
          <div key={tick} className={tick === 0 ? "tick zero" : "tick"} style={{ bottom: share(tick - bottom) }}>
            {formatRoundly(tick)}
          </div>
        ))}
        <div
          className="columns"
          role="slider"
          tabIndex={0}
          aria-label={what}
          aria-valuemin={1}
          aria-valuemax={columns.length}
          aria-valuenow={(chosen ?? columns.length - 1) + 1}
          aria-valuetext={
            column ? `${nameOf(column)}: ${formatCents(column.netCents)}` : "The arrow keys go through the days"
          }
          onPointerMove={point}
          onPointerLeave={() => setChosen(undefined)}
          onKeyDown={step}
          onBlur={() => setChosen(undefined)}
        >
          {columns.map(({ from, netCents }, index) => (
            <div key={from} className={index === chosen ? "band chosen" : "band"}>
              <div
                className={netCents < 0 ? "bar below" : "bar"}
                style={{ height: share(Math.abs(netCents)), bottom: share(Math.min(netCents, 0) - bottom) }}
              />
              {index === highest && netCents > 0 && (
                <span className={edgeOf(index, columns.length)} style={{ bottom: share(netCents - bottom) }}>
                  {formatRoundly(netCents)}
                </span>
              )}
            </div>
          ))}
        </div>
        {column && chosen !== undefined && <Tooltip column={column} position={(chosen + 0.5) / columns.length} />}
      </div>
      <div className="days">
        {labelled(columns).map(({ from }) => (
          <span key={from}>{formatDay(from, shortly)}</span>
        ))}
      </div>
      <details>
        <summary>Show the numbers</summary>
        <Table
          caption={what}
          rows={columns}
          rowKey={({ from }) => from}
          empty="No days"
          columns={[
            { head: isPerWeek(period) ? "Week" : "Day", cell: nameOf },
            { head: "Sales", cell: ({ sales }) => sales, isNumber: true },
            { head: "Refunds", cell: ({ refundCents }) => formatCents(refundCents), isNumber: true },
            { head: "Net sales", cell: ({ netCents }) => formatCents(netCents), isNumber: true },
          ]}
        />
      </details>
    </figure>
  );
}

/** The label of the highest column stays inside the chart at its ends. */
const edgeOf = (index: number, count: number) =>
  index < count * 0.05 ? "peak at-start" : index > count * 0.95 ? "peak at-end" : "peak";

/** Four days, evenly spread, both ends included. */
const labelled = (columns: Column[]) =>
  columns.length <= 4
    ? columns
    : [0, 1, 2, 3].flatMap((part) => columns[Math.round((part * (columns.length - 1)) / 3)] ?? []);

function Tooltip({ column, position }: { column: Column; position: number }) {
  const style: CSSProperties = position < 0.5 ? { left: `${100 * position}%` } : { right: `${100 * (1 - position)}%` };
  return (
    <div className="tooltip" style={style} aria-hidden="true">
      <strong>{formatCents(column.netCents)}</strong>
      <span>{nameOf(column)}</span>
      <span>{column.sales === 1 ? "1 sale" : `${column.sales} sales`}</span>
      {column.refundCents > 0 && <span>{formatCents(column.refundCents)} refunded</span>}
    </div>
  );
}

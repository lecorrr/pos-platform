import { keepPreviousData, useQuery } from "@tanstack/react-query";
import { Link } from "react-router";
import { answer, api } from "../api/client";
import type { DailySales, ProductSales } from "../api/office";
import { SalesChart } from "../charts/SalesChart";
import { Filters, useFilters } from "../ui/filters";
import { Loaded } from "../ui/Loaded";
import { Page } from "../ui/Page";
import { Table } from "../ui/Table";
import { formatCents } from "../values/money";
import { daysIn, type Period, periodBefore } from "../values/time";
import { openCountQuery } from "./Discrepancies";

export function Overview() {
  const filters = useFilters();
  const { period, storeId, query } = filters;
  const openCount = useQuery(openCountQuery).data ?? 0;
  const dailySales = (days: Period) =>
    answer(api.GET("/reports/daily-sales", { params: { query: { ...days, storeId } } }));
  // Both periods come together, and with the period they are about, so that the page never mixes two of them.
  const sales = useQuery({
    queryKey: ["daily-sales", query],
    queryFn: async () => {
      const [rows, before] = await Promise.all([dailySales(period), dailySales(periodBefore(period))]);
      return { period, rows, before };
    },
    placeholderData: keepPreviousData,
  });
  const products = useQuery({
    queryKey: ["top-products", query],
    queryFn: () => answer(api.GET("/reports/top-products", { params: { query: { ...query, limit: 10 } } })),
    placeholderData: keepPreviousData,
  });
  return (
    <Page title="Overview">
      {openCount > 0 && (
        <p className="notice">
          {openCount === 1 ? "One thing does" : `${openCount} things do`} not add up.{" "}
          <Link to="/discrepancies">Look at the discrepancies</Link>
        </p>
      )}
      <Filters filters={filters} />
      <Loaded query={sales}>
        {({ rows, before, period: shown }) => (
          <>
            <Figures now={totalOf(rows)} before={totalOf(before)} days={daysIn(shown).length} />
            <SalesChart rows={rows} period={shown} />
          </>
        )}
      </Loaded>
      <h2>Best sellers</h2>
      <Loaded query={products}>{(rows) => <BestSellers rows={rows} />}</Loaded>
    </Page>
  );
}

type Total = { netCents: number; soldCents: number; refundCents: number; sales: number };

function totalOf(rows: DailySales[]): Total {
  const sum = (value: (row: DailySales) => number) => rows.reduce((total, row) => total + value(row), 0);
  const soldCents = sum((row) => row.netCents);
  const refundCents = sum((row) => row.refundNetCents);
  return { netCents: soldCents - refundCents, soldCents, refundCents, sales: sum((row) => row.sales) };
}

function Figures({ now, before, days }: { now: Total; before: Total; days: number }) {
  const average = ({ soldCents, sales }: Total) => (sales === 0 ? 0 : Math.round(soldCents / sales));
  return (
    <>
      <dl className="figures">
        <Figure label="Net sales" value={formatCents(now.netCents)} now={now.netCents} before={before.netCents} />
        <Figure label="Sales" value={now.sales.toLocaleString("en-US")} now={now.sales} before={before.sales} />
        <Figure label="Average sale" value={formatCents(average(now))} now={average(now)} before={average(before)} />
        <Figure
          label="Refunds"
          value={formatCents(now.refundCents)}
          now={now.refundCents}
          before={before.refundCents}
          isBetterLow
        />
      </dl>
      <p className="quiet">
        Before tax. {before.sales > 0 ? "Changes are against" : "Nothing was sold in"} the{" "}
        {days === 1 ? "day" : `${days} days`} before.
      </p>
    </>
  );
}

type FigureProps = { label: string; value: string; now: number; before: number; isBetterLow?: boolean };

function Figure({ label, value, now, before, isBetterLow = false }: FigureProps) {
  const change = before > 0 ? (now - before) / before : undefined;
  const isGood = change !== undefined && change > 0 !== isBetterLow;
  return (
    <div>
      <dt>{label}</dt>
      <dd>
        <strong>{value}</strong>
        {change !== undefined && (
          <span className={change === 0 ? "change" : `change ${isGood ? "good" : "bad"}`}>
            {change.toLocaleString("en-US", { style: "percent", maximumFractionDigits: 1, signDisplay: "exceptZero" })}
          </span>
        )}
      </dd>
    </div>
  );
}

function BestSellers({ rows }: { rows: ProductSales[] }) {
  const highest = Math.max(...rows.map((row) => row.netCents), 1);
  return (
    <Table
      caption="Best sellers"
      rows={rows}
      rowKey={(row) => row.productId}
      empty="Nothing was sold in these days."
      columns={[
        { head: "Product", cell: (row) => row.name },
        { head: "Sold", cell: (row) => row.quantity.toLocaleString("en-US"), isNumber: true },
        { head: "Net sales", cell: (row) => formatCents(row.netCents), isNumber: true },
        {
          head: "Compared",
          cell: (row) => <div className="share" style={{ width: `${(100 * Math.max(row.netCents, 0)) / highest}%` }} />,
        },
      ]}
    />
  );
}

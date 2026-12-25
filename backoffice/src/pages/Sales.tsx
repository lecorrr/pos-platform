import { Link } from "react-router";
import { answer, api } from "../api/client";
import type { SaleSummary } from "../api/office";
import { usePlaces } from "../api/queries";
import { Filters, useFilters } from "../ui/filters";
import { Page } from "../ui/Page";
import { PagedTable } from "../ui/PagedTable";
import { usePages } from "../ui/pages";
import { formatCents } from "../values/money";
import { formatTime, lastDays } from "../values/time";

export function Sales() {
  const filters = useFilters((until) => lastDays(7, until));
  const { query } = filters;
  const { timeZone, storeName, registerName } = usePlaces();
  const sales = usePages(["sales", query], (after) =>
    answer(api.GET("/sales", { params: { query: { ...query, after } } })),
  );
  return (
    <Page title="Sales">
      <Filters filters={filters} />
      <PagedTable
        caption="Sales"
        pages={sales}
        rowKey={(sale: SaleSummary) => sale.saleId}
        empty="No sales in these days."
        columns={[
          {
            head: "Time",
            cell: (sale) => (
              <Link to={`/sales/${sale.saleId}`}>{formatTime(sale.occurredAt, timeZone(sale.storeId))}</Link>
            ),
          },
          { head: "Store", cell: (sale) => storeName(sale.storeId) },
          { head: "Register", cell: (sale) => registerName(sale.registerId) },
          { head: "Cashier", cell: (sale) => sale.cashier },
          {
            head: "Refunded",
            cell: (sale) => sale.refundedCents > 0 && formatCents(sale.refundedCents),
            isNumber: true,
          },
          { head: "Total", cell: (sale) => formatCents(sale.totalCents), isNumber: true },
        ]}
      />
    </Page>
  );
}

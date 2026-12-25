import { keepPreviousData, useQuery } from "@tanstack/react-query";
import { answer, api } from "../api/client";
import { Filters, useFilters } from "../ui/filters";
import { Loaded } from "../ui/Loaded";
import { Page } from "../ui/Page";
import { Table } from "../ui/Table";
import { formatCents, formatRate } from "../values/money";
import { lastMonth } from "../values/time";

export function SalesTax() {
  const filters = useFilters(lastMonth);
  const { query } = filters;
  const report = useQuery({
    queryKey: ["sales-tax", query],
    queryFn: () => answer(api.GET("/reports/sales-tax", { params: { query } })),
    placeholderData: keepPreviousData,
  });
  return (
    <Page title="Sales tax">
      <p>What to declare for a period, refunds taken off. Without a choice of your own it is the month before.</p>
      <Filters filters={filters} />
      <Loaded query={report}>
        {({ jurisdictions, exemptCents, dueCents, collectedCents }) => (
          <>
            <Table
              caption="Sales tax by jurisdiction"
              rows={jurisdictions}
              rowKey={(row) => `${row.jurisdiction} ${row.rateMillionths}`}
              empty="Nothing was taxed in these days."
              columns={[
                { head: "Jurisdiction", cell: (row) => row.jurisdiction },
                { head: "Rate", cell: (row) => formatRate(row.rateMillionths), isNumber: true },
                { head: "Taxable sales", cell: (row) => formatCents(row.taxableCents), isNumber: true },
                { head: "Tax due", cell: (row) => formatCents(row.dueCents), isNumber: true },
              ]}
              foot={
                <tr>
                  <th scope="row" colSpan={3}>
                    Tax due
                  </th>
                  <td className="number">{formatCents(dueCents)}</td>
                </tr>
              }
            />
            <p className="quiet">
              Exempt sales: {formatCents(exemptCents)}. Customers paid {formatCents(collectedCents)} in tax, which is{" "}
              {formatCents(collectedCents - dueCents)} apart from what is due: every sale is rounded to a cent by
              itself, and the declaration once.
            </p>
          </>
        )}
      </Loaded>
    </Page>
  );
}

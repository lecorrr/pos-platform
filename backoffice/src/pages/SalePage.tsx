import { useQuery } from "@tanstack/react-query";
import { useParams } from "react-router";
import { answer, api } from "../api/client";
import type { SaleDetails } from "../api/office";
import { usePlaces } from "../api/queries";
import { Loaded } from "../ui/Loaded";
import { Page } from "../ui/Page";
import { Status } from "../ui/Status";
import { Table } from "../ui/Table";
import { formatCents, formatRate } from "../values/money";
import { formatDay, formatTime } from "../values/time";

export function SalePage() {
  const { saleId = "" } = useParams();
  const sale = useQuery({
    queryKey: ["sale", saleId],
    queryFn: () => answer(api.GET("/sales/{saleId}", { params: { path: { saleId } } })),
  });
  return (
    <Page title="Sale">
      <Loaded query={sale}>{(details) => <Details sale={details} />}</Loaded>
    </Page>
  );
}

function Details({ sale }: { sale: SaleDetails }) {
  const { timeZone, storeName, registerName } = usePlaces();
  const { summary } = sale;
  return (
    <>
      <p>
        {formatTime(summary.occurredAt, timeZone(summary.storeId))} at {storeName(summary.storeId)},{" "}
        {registerName(summary.registerId)}, sold by {summary.cashier}.{" "}
        <a href={sale.receiptAddress} target="_blank" rel="noreferrer">
          Receipt of the customer
        </a>
      </p>
      <Table
        caption="What was sold"
        rows={sale.lines}
        rowKey={(line) => line.lineNo}
        empty="Nothing"
        columns={[
          { head: "Product", cell: (line) => line.productName },
          { head: "Quantity", cell: (line) => line.quantity, isNumber: true },
          { head: "Refunded", cell: (line) => line.refundedQuantity || "", isNumber: true },
          { head: "Price", cell: (line) => formatCents(line.unitPriceCents), isNumber: true },
          { head: "Saved", cell: (line) => line.savedCents > 0 && formatCents(line.savedCents), isNumber: true },
          { head: "Net", cell: (line) => formatCents(line.netCents), isNumber: true },
          { head: "Tax", cell: (line) => formatCents(line.taxCents), isNumber: true },
        ]}
        foot={
          <tr>
            <th scope="row" colSpan={6}>
              Total
            </th>
            <td className="number">{formatCents(summary.totalCents)}</td>
          </tr>
        }
      />
      <div className="side-by-side">
        <section>
          <h2>Tax</h2>
          <Table
            caption="Tax"
            rows={sale.taxes}
            rowKey={(tax) => tax.taxCategory}
            empty="This sale is exempt."
            columns={[
              { head: "Category", cell: (tax) => tax.taxCategory },
              { head: "Rate", cell: (tax) => formatRate(tax.rateMillionths), isNumber: true },
              { head: "Taxable", cell: (tax) => formatCents(tax.taxableCents), isNumber: true },
              { head: "Tax", cell: (tax) => formatCents(tax.taxCents), isNumber: true },
            ]}
          />
        </section>
        <section>
          <h2>Payment</h2>
          <Table
            caption="Payment"
            rows={sale.tenders.map((tender, index) => ({ ...tender, index }))}
            rowKey={(tender) => tender.index}
            empty="Paid with points."
            columns={[
              { head: "Paid with", cell: (tender) => (tender.kind === "CASH" ? "Cash" : `Card, ${tender.card}`) },
              { head: "Amount", cell: (tender) => formatCents(tender.amountCents), isNumber: true },
              {
                head: "Paid out by the processor",
                cell: (tender) =>
                  tender.kind === "CARD" &&
                  (tender.settledOn ? (
                    <Status kind="good">{formatDay(tender.settledOn)}</Status>
                  ) : (
                    <Status kind="quiet">Not yet</Status>
                  )),
              },
            ]}
          />
          {sale.cashRoundingCents !== 0 && (
            <p className="quiet">The total in cash was rounded by {formatCents(sale.cashRoundingCents)}.</p>
          )}
        </section>
      </div>
    </>
  );
}

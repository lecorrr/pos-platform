import { queryOptions } from "@tanstack/react-query";
import { useState } from "react";
import { Link, useSearchParams } from "react-router";
import { answer, api } from "../api/client";
import type { Discrepancy, DiscrepancyKind } from "../api/office";
import { usePlaces } from "../api/queries";
import { Dialog } from "../ui/Dialog";
import { Field, Form, text, useChange } from "../ui/Form";
import { ErrorMessage } from "../ui/Loaded";
import { Page } from "../ui/Page";
import { PagedTable } from "../ui/PagedTable";
import { usePages } from "../ui/pages";
import { Status } from "../ui/Status";
import { formatCents } from "../values/money";
import { formatTime } from "../values/time";

export const openCountQuery = queryOptions({
  queryKey: ["discrepancies", "count"],
  queryFn: async () => (await answer(api.GET("/discrepancies", { params: { query: { limit: 1 } } }))).openCount,
  refetchInterval: 60_000,
});

const names: Record<DiscrepancyKind, string> = {
  QUARANTINED_ENTRY: "Unreadable entry",
  PRICE_DIFFERS: "Other price than ours",
  REWARD_WITHOUT_POINTS: "Reward without points",
  REFUND_WITHOUT_SALE: "Refund of an unknown sale",
  REFUND_TOO_LARGE: "Refund too large",
  DRAWER_DIFFERS: "Cash does not match",
  PAID_WITHOUT_SALE: "Paid out without a sale",
  CARD_AMOUNT_DIFFERS: "Other card amount than ours",
  NOT_SETTLED: "Not paid out",
};

export function Discrepancies() {
  const [params, setParams] = useSearchParams();
  const onlyOpen = params.get("show") !== "all";
  const { timeZone, storeName, registerName } = usePlaces();
  const [closing, setClosing] = useState<Discrepancy>();
  const discrepancies = usePages(["discrepancies", onlyOpen], (after) =>
    answer(api.GET("/discrepancies", { params: { query: { open: onlyOpen, after } } })),
  );
  const retry = useChange(
    (discrepancyId: string) =>
      answer(api.POST("/discrepancies/{discrepancyId}/retry", { params: { path: { discrepancyId } } })),
    { refreshes: [["discrepancies"]] },
  );
  const amount = (cents: number | undefined) => cents !== undefined && formatCents(cents);
  return (
    <Page title="Discrepancies">
      <p>
        What happened at a till counts, even if it does not add up. It is listed here until somebody has looked at it.
      </p>
      <div className="filters">
        <label>
          <span>Show</span>
          <select
            value={onlyOpen ? "open" : "all"}
            onChange={(event) => setParams(event.target.value === "all" ? { show: "all" } : {})}
          >
            <option value="open">Open ones</option>
            <option value="all">All</option>
          </select>
        </label>
      </div>
      <div role="alert">
        <ErrorMessage error={retry.error} />
      </div>
      <PagedTable
        caption="Discrepancies"
        pages={discrepancies}
        rowKey={(found: Discrepancy) => found.discrepancyId}
        empty={onlyOpen ? "Everything adds up." : "Nothing was ever wrong."}
        columns={[
          { head: "Found", cell: (found) => formatTime(found.foundAt, timeZone(found.storeId)) },
          {
            head: "What",
            cell: (found) => (
              <>
                <strong>{names[found.kind]}</strong>
                <br />
                {found.detail}
                {found.saleId && (
                  <>
                    <br />
                    <Link to={`/sales/${found.saleId}`}>See the sale</Link>
                  </>
                )}
              </>
            ),
          },
          {
            head: "Where",
            cell: (found) => [storeName(found.storeId), registerName(found.registerId)].filter(Boolean).join(", "),
          },
          { head: "Expected", cell: (found) => amount(found.expectedCents), isNumber: true },
          { head: "Actual", cell: (found) => amount(found.actualCents), isNumber: true },
          {
            head: "State",
            cell: (found) =>
              found.closedAt ? (
                <>
                  <Status kind="good">{found.closedBy ?? "Resolved itself"}</Status>
                  <br />
                  {found.closingNote}
                </>
              ) : (
                <div className="actions">
                  {found.kind === "QUARANTINED_ENTRY" && (
                    <button type="button" disabled={retry.isPending} onClick={() => retry.mutate(found.discrepancyId)}>
                      Try again
                    </button>
                  )}
                  <button type="button" onClick={() => setClosing(found)}>
                    Close
                  </button>
                </div>
              ),
          },
        ]}
      />
      {closing && <ClosingDialog found={closing} close={() => setClosing(undefined)} />}
    </Page>
  );
}

function ClosingDialog({ found, close }: { found: Discrepancy; close: () => void }) {
  const params = { path: { discrepancyId: found.discrepancyId } };
  const settle = useChange(
    (form: FormData) =>
      answer(api.POST("/discrepancies/{discrepancyId}/closing", { params, body: { note: text(form, "note") } })),
    { refreshes: [["discrepancies"]], done: close },
  );
  return (
    <Dialog title={names[found.kind]} close={close}>
      <p>{found.detail}</p>
      <Form change={settle} button="Close it">
        <Field
          label="What was the matter?"
          name="note"
          minLength={3}
          maxLength={500}
          hint="Your name is kept with it."
          required
        />
      </Form>
    </Dialog>
  );
}

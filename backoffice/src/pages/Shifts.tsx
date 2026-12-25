import { answer, api } from "../api/client";
import type { Shift } from "../api/office";
import { usePlaces } from "../api/queries";
import { Filters, useFilters } from "../ui/filters";
import { Page } from "../ui/Page";
import { PagedTable } from "../ui/PagedTable";
import { usePages } from "../ui/pages";
import { Status } from "../ui/Status";
import { formatCents } from "../values/money";
import { formatTime } from "../values/time";

export function Shifts() {
  const filters = useFilters();
  const { storeId } = filters;
  const { timeZone, storeName, registerName } = usePlaces();
  const shifts = usePages(["shifts", storeId], (after) =>
    answer(api.GET("/shifts", { params: { query: { storeId, after } } })),
  );
  const amount = (cents: number | undefined) => cents !== undefined && formatCents(cents);
  return (
    <Page title="Shifts">
      <Filters filters={filters} hasPeriod={false} />
      <PagedTable
        caption="Shifts"
        pages={shifts}
        rowKey={(shift: Shift) => shift.shiftId}
        empty="No till has been opened yet."
        columns={[
          { head: "Opened", cell: (shift) => formatTime(shift.openedAt, timeZone(shift.storeId)) },
          { head: "By", cell: (shift) => shift.openedBy },
          { head: "Store", cell: (shift) => storeName(shift.storeId) },
          { head: "Register", cell: (shift) => registerName(shift.registerId) },
          {
            head: "Closed",
            cell: (shift) =>
              shift.closedAt ? (
                formatTime(shift.closedAt, timeZone(shift.storeId))
              ) : (
                <Status kind="quiet">Still open</Status>
              ),
          },
          { head: "Change at the start", cell: (shift) => amount(shift.floatCents), isNumber: true },
          { head: "Expected", cell: (shift) => amount(shift.expectedCents), isNumber: true },
          { head: "Counted", cell: (shift) => amount(shift.countedCents), isNumber: true },
          { head: "Difference", cell: (shift) => <Difference shift={shift} />, isNumber: true },
        ]}
      />
    </Page>
  );
}

function Difference({ shift: { expectedCents, countedCents } }: { shift: Shift }) {
  if (expectedCents === undefined || countedCents === undefined) return null;
  const cents = countedCents - expectedCents;
  return cents === 0 ? <Status kind="good">None</Status> : <Status kind="warning">{formatCents(cents)}</Status>;
}

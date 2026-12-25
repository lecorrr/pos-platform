import { answer, api } from "../api/client";
import type { Settlement } from "../api/office";
import { Field, Form, useChange } from "../ui/Form";
import { Page } from "../ui/Page";
import { PagedTable } from "../ui/PagedTable";
import { usePages } from "../ui/pages";
import { Status } from "../ui/Status";
import { formatCents } from "../values/money";
import { formatDay, formatTime } from "../values/time";

const LARGEST_BYTES = 10 * 1024 * 1024;

/** The file goes straight to storage. The API only says where, and reads it from there. */
async function upload(form: FormData) {
  const file = form.get("file");
  if (!(file instanceof File) || file.size === 0) throw new Error("The file is empty");
  if (file.size > LARGEST_BYTES) throw new Error("The file has more than 10 MB");
  const { url, method, headers } = await answer(
    api.POST("/settlements", { body: { fileName: file.name, sizeBytes: file.size } }),
  );
  const response = await fetch(url, { method, headers, body: file });
  if (!response.ok) throw new Error(`The file did not arrive (${response.status}). Please try again.`);
}

export function Settlements() {
  const settlements = usePages(
    ["settlements"],
    (after) => answer(api.GET("/settlements", { params: { query: { after } } })),
    { asksAgain: (settlement: Settlement) => settlement.state === "WAITING" },
  );
  const send = useChange(upload, { refreshes: [["settlements"]] });
  const amount = (cents: number | undefined) => cents !== undefined && formatCents(cents);
  return (
    <Page title="Settlements">
      <p>
        What the card processor says it paid out, one file per day. Every line is compared with the card payments of the
        tills, and what does not match becomes a discrepancy.
      </p>
      <Form change={send} button="Upload">
        <Field
          label="Settlement file"
          name="file"
          type="file"
          accept=".csv,text/csv"
          hint="CSV with the columns processor_ref, settled_on, amount and fee"
          required
        />
      </Form>
      <PagedTable
        caption="Settlements"
        pages={settlements}
        rowKey={(settlement) => settlement.settlementId}
        empty="No files yet."
        columns={[
          { head: "File", cell: (settlement) => settlement.fileName },
          // Uploaded by a person, not by a shop: in their own time zone.
          { head: "Uploaded", cell: (settlement) => formatTime(settlement.uploadedAt, undefined) },
          { head: "State", cell: (settlement) => <State settlement={settlement} /> },
          { head: "Paid out on", cell: ({ settledOn }) => settledOn && formatDay(settledOn) },
          { head: "Payments", cell: (settlement) => settlement.payments, isNumber: true },
          { head: "Gross", cell: (settlement) => amount(settlement.grossCents), isNumber: true },
          { head: "Fees", cell: (settlement) => amount(settlement.feeCents), isNumber: true },
        ]}
      />
    </Page>
  );
}

function State({ settlement: { state, rejection } }: { settlement: Settlement }) {
  if (state === "WAITING") return <Status kind="quiet">Being read</Status>;
  if (state === "IMPORTED") return <Status kind="good">Compared</Status>;
  return (
    <>
      <Status kind="bad">Not taken</Status>
      <br />
      {rejection}
    </>
  );
}

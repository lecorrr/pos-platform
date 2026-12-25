import { useQuery } from "@tanstack/react-query";
import { useState } from "react";
import { useParams } from "react-router";
import { answer, api } from "../api/client";
import type { StoreTaxes, TaxCategory } from "../api/office";
import { usePlaces } from "../api/queries";
import { Field, Form, useChange } from "../ui/Form";
import { Loaded } from "../ui/Loaded";
import { Page } from "../ui/Page";
import { Table } from "../ui/Table";
import { formatRate, parseRate, RATE } from "../values/money";

export function Taxes({ isOwner }: { isOwner: boolean }) {
  const { storeId = "" } = useParams();
  const { storeName } = usePlaces();
  const taxes = useQuery({
    queryKey: ["taxes", storeId],
    queryFn: () => answer(api.GET("/stores/{storeId}/taxes", { params: { path: { storeId } } })),
    // Loading them again would throw away what somebody is typing.
    refetchOnWindowFocus: false,
  });
  return (
    <Page title={`Taxes of ${storeName(storeId)}`}>
      <p>
        Every product has a tax category, and a category has a rate for each jurisdiction that taxes it here. A category
        without rates is exempt. New rates apply as soon as the tills have them, within half a minute.
      </p>
      <Loaded query={taxes}>
        {({ categories }) =>
          isOwner ? <TaxEditor storeId={storeId} categories={categories} /> : <TaxTable categories={categories} />
        }
      </Loaded>
    </Page>
  );
}

function TaxTable({ categories }: { categories: TaxCategory[] }) {
  return (
    <Table
      caption="Tax rates"
      rows={categories}
      rowKey={({ name }) => name}
      empty="No tax categories yet."
      columns={[
        { head: "Category", cell: ({ name }) => name },
        {
          head: "Rates",
          cell: ({ rates }) =>
            rates.map((rate) => `${rate.jurisdiction} ${formatRate(rate.rateMillionths)}`).join(", ") || "Exempt",
        },
      ]}
    />
  );
}

type DraftRate = { key: number; jurisdiction: string; rate: string };
type Draft = { key: number; name: string; isNew: boolean; rates: DraftRate[] };

let lastKey = 0;
const newKey = () => ++lastKey;

const draftOf = ({ name, rates }: TaxCategory): Draft => ({
  key: newKey(),
  name,
  isNew: false,
  rates: rates.map(({ jurisdiction, rateMillionths }) => ({
    key: newKey(),
    jurisdiction,
    rate: formatRate(rateMillionths),
  })),
});

const taxesOf = (drafts: Draft[]): StoreTaxes => ({
  categories: drafts.map(({ name, rates }) => ({
    name: name.trim(),
    rates: rates.map(({ jurisdiction, rate }) => ({
      jurisdiction: jurisdiction.trim(),
      rateMillionths: parseRate(rate.trim()),
    })),
  })),
});

function TaxEditor({ storeId, categories }: { storeId: string; categories: TaxCategory[] }) {
  const [drafts, setDrafts] = useState(() => categories.map(draftOf));
  const save = useChange(
    async () => answer(api.PUT("/stores/{storeId}/taxes", { params: { path: { storeId } }, body: taxesOf(drafts) })),
    { refreshes: [["taxes"]] },
  );
  const change = (key: number, changes: Partial<Draft>) =>
    setDrafts(drafts.map((draft) => (draft.key === key ? { ...draft, ...changes } : draft)));
  const changeRate = (draft: Draft, key: number, changes: Partial<DraftRate>) =>
    change(draft.key, { rates: draft.rates.map((rate) => (rate.key === key ? { ...rate, ...changes } : rate)) });

  return (
    <Form change={save} button="Save the rates">
      {drafts.map((draft) => (
        <fieldset key={draft.key}>
          <legend>{draft.isNew ? "New category" : draft.name}</legend>
          {draft.isNew && (
            <Field
              label="Name"
              value={draft.name}
              pattern="[a-z][a-z0-9\-]{0,39}"
              hint="Small letters, digits and dashes, such as prepared-food"
              onChange={(event) => change(draft.key, { name: event.target.value })}
              required
            />
          )}
          {draft.rates.length === 0 && <p className="quiet">Exempt</p>}
          {draft.rates.map((rate) => (
            <div key={rate.key} className="rate">
              <Field
                label="Jurisdiction"
                value={rate.jurisdiction}
                maxLength={100}
                onChange={(event) => changeRate(draft, rate.key, { jurisdiction: event.target.value })}
                required
              />
              <Field
                label="Rate"
                value={rate.rate}
                inputMode="decimal"
                pattern={RATE}
                title="A rate such as 8.875%"
                onChange={(event) => changeRate(draft, rate.key, { rate: event.target.value })}
                required
              />
              <button
                type="button"
                aria-label={`Remove ${rate.jurisdiction} from ${draft.name}`}
                onClick={() => change(draft.key, { rates: draft.rates.filter((each) => each !== rate) })}
              >
                Remove
              </button>
            </div>
          ))}
          <button
            type="button"
            onClick={() =>
              change(draft.key, { rates: [...draft.rates, { key: newKey(), jurisdiction: "", rate: "" }] })
            }
          >
            Add a rate<span className="for-readers"> to {draft.name}</span>
          </button>
        </fieldset>
      ))}
      <button type="button" onClick={() => setDrafts([...drafts, { key: newKey(), name: "", isNew: true, rates: [] }])}>
        Add a category
      </button>
      {save.isSuccess && (
        <p role="status" className="notice good">
          {save.data.changed === 0 ? "Nothing was different." : "Saved. The tills get the new rates now."}
        </p>
      )}
    </Form>
  );
}

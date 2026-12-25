import { useQuery } from "@tanstack/react-query";
import { useDeferredValue, useState } from "react";
import { answer, api } from "../api/client";
import type { Product } from "../api/office";
import { storesQuery } from "../api/queries";
import { Confirmation, Dialog } from "../ui/Dialog";
import { Choice, Field, Form, text, useChange } from "../ui/Form";
import { Page } from "../ui/Page";
import { PagedTable } from "../ui/PagedTable";
import { usePages } from "../ui/pages";
import { CENTS, formatCents, parseCents } from "../values/money";

type Task = { what: "add" } | { what: "change" | "retire"; product: Product };

export function Products() {
  const [typed, setTyped] = useState("");
  const [task, setTask] = useState<Task>();
  const search = useDeferredValue(typed.trim());
  const products = usePages(["products", search], (after) =>
    answer(api.GET("/products", { params: { query: { search: search || undefined, after } } })),
  );
  const close = () => setTask(undefined);
  return (
    <Page
      title="Products"
      actions={
        <button type="button" className="main" onClick={() => setTask({ what: "add" })}>
          Add a product
        </button>
      }
    >
      <div className="filters">
        <label>
          <span>Search</span>
          <input
            type="search"
            value={typed}
            maxLength={100}
            placeholder="Name, SKU or barcode"
            onChange={(event) => setTyped(event.target.value)}
          />
        </label>
      </div>
      <PagedTable
        caption="Products"
        pages={products}
        rowKey={(product: Product) => product.productId}
        empty={search ? `Nothing is called ${search}.` : "No products yet."}
        columns={[
          { head: "Product", cell: (product) => product.name },
          { head: "SKU", cell: (product) => <code>{product.sku}</code> },
          { head: "Barcode", cell: (product) => product.barcode && <code>{product.barcode}</code> },
          { head: "Tax category", cell: (product) => product.taxCategory },
          { head: "Price", cell: (product) => formatCents(product.priceCents), isNumber: true },
          {
            head: "Actions",
            cell: (product) => (
              <div className="actions">
                <TaskButton verb="Change" product={product} start={() => setTask({ what: "change", product })} />
                <TaskButton verb="Stop selling" product={product} start={() => setTask({ what: "retire", product })} />
              </div>
            ),
          },
        ]}
      />
      {task?.what === "add" && <ProductDialog close={close} />}
      {task?.what === "change" && <ProductDialog product={task.product} close={close} />}
      {task?.what === "retire" && <RetireDialog product={task.product} close={close} />}
    </Page>
  );
}

function TaskButton({ verb, product, start }: { verb: string; product: Product; start: () => void }) {
  return (
    <button type="button" aria-label={`${verb}: ${product.name}`} onClick={start}>
      {verb}
    </button>
  );
}

function ProductDialog({ product, close }: { product?: Product; close: () => void }) {
  // Tax categories belong to the merchant, so any store knows them all.
  const storeId = useQuery(storesQuery).data?.[0]?.storeId ?? "";
  const taxes = useQuery({
    queryKey: ["taxes", storeId],
    queryFn: () => answer(api.GET("/stores/{storeId}/taxes", { params: { path: { storeId } } })),
    enabled: storeId !== "",
  });
  const save = useChange(
    (form: FormData) =>
      answer(
        api.PUT("/products", {
          body: {
            products: [
              {
                sku: product?.sku ?? text(form, "sku"),
                barcode: text(form, "barcode") || undefined,
                name: text(form, "name"),
                taxCategory: text(form, "taxCategory"),
                priceCents: parseCents(text(form, "price")),
              },
            ],
          },
        }),
      ),
    { refreshes: [["products"]], done: close },
  );
  return (
    <Dialog title={product ? product.name : "Add a product"} close={close}>
      <Form change={save} button="Save">
        <Field label="Name" name="name" defaultValue={product?.name} maxLength={200} required />
        {product ? (
          <p className="quiet">
            SKU <code>{product.sku}</code>
          </p>
        ) : (
          <Field
            label="SKU"
            name="sku"
            pattern="[A-Za-z0-9._\-]{1,40}"
            hint="Your own number for it, which stays the same. Letters, digits, dots and dashes."
            required
          />
        )}
        <Field
          label="Barcode"
          name="barcode"
          defaultValue={product?.barcode}
          pattern="[0-9]{8,14}"
          hint="8 to 14 digits"
        />
        {/* The categories arrive a moment later, and only then can one of them be the chosen one. */}
        <Choice key={taxes.status} label="Tax category" name="taxCategory" defaultValue={product?.taxCategory} required>
          {taxes.data?.categories.map(({ name }) => (
            <option key={name}>{name}</option>
          ))}
        </Choice>
        <Field
          label="Price"
          name="price"
          inputMode="decimal"
          pattern={CENTS}
          defaultValue={product && (product.priceCents / 100).toFixed(2)}
          hint="In dollars, before tax, such as 4.50"
          required
        />
      </Form>
    </Dialog>
  );
}

function RetireDialog({ product, close }: { product: Product; close: () => void }) {
  const retire = useChange(
    () => answer(api.DELETE("/products/{productId}", { params: { path: { productId: product.productId } } })),
    { refreshes: [["products"]], done: close },
  );
  return (
    <Confirmation title={`Stop selling ${product.name}?`} close={close} change={retire} button="Stop selling it">
      The tills forget it within half a minute, and its promotions end. Sales of the past stay as they are.
    </Confirmation>
  );
}

import { useQuery } from "@tanstack/react-query";
import { useState } from "react";
import { Link } from "react-router";
import { answer, api } from "../api/client";
import type { CashRounding, EnrolmentCode, RegisterInfo, Store } from "../api/office";
import { registersQuery, storesQuery } from "../api/queries";
import { Confirmation, Dialog } from "../ui/Dialog";
import { Choice, Field, Form, text, useChange } from "../ui/Form";
import { ErrorMessage, Loaded } from "../ui/Loaded";
import { Page } from "../ui/Page";
import { Status } from "../ui/Status";
import { Table } from "../ui/Table";
import { formatTime } from "../values/time";

export function Stores({ isOwner }: { isOwner: boolean }) {
  const [isAdding, setAdding] = useState(false);
  const stores = useQuery(storesQuery);
  return (
    <Page
      title="Stores"
      actions={
        isOwner && (
          <button type="button" className="main" onClick={() => setAdding(true)}>
            Add a store
          </button>
        )
      }
    >
      <Loaded query={stores}>
        {(all) => (
          <>
            {all.length === 0 && <p className="empty">No stores yet.</p>}
            {all.map((store) => (
              <StoreSection key={store.storeId} store={store} />
            ))}
          </>
        )}
      </Loaded>
      {isAdding && <StoreDialog close={() => setAdding(false)} />}
    </Page>
  );
}

function StoreSection({ store }: { store: Store }) {
  // The tills report every half minute.
  const registers = useQuery({ ...registersQuery, refetchInterval: 30_000 });
  const [isAdding, setAdding] = useState(false);
  const [lost, setLost] = useState<RegisterInfo>();
  const [code, setCode] = useState<EnrolmentCode>();
  const issueCode = useChange(
    (registerId: string) =>
      answer(api.POST("/registers/{registerId}/enrolment-code", { params: { path: { registerId } } })),
    { refreshes: [["registers"]], done: setCode },
  );
  return (
    <section className="store" aria-label={store.name}>
      <header className="page-header">
        <h2>{store.name}</h2>
        <div className="actions">
          <Link to={`/stores/${store.storeId}/taxes`}>Taxes</Link>
          <button type="button" onClick={() => setAdding(true)}>
            Add a register
          </button>
        </div>
      </header>
      <p className="quiet">
        {store.address}. Time zone {store.timeZone}
        {store.cashRounding === "NEAREST_NICKEL" && ", cash is rounded to five cents"}.
      </p>
      <div role="alert">
        <ErrorMessage error={issueCode.error} />
      </div>
      <Loaded query={registers}>
        {(all) => (
          <Table
            caption={`Registers of ${store.name}`}
            rows={all.filter((register) => register.storeId === store.storeId)}
            rowKey={(register) => register.registerId}
            empty="No registers yet."
            columns={[
              { head: "Register", cell: (register) => register.name },
              { head: "State", cell: (register) => <RegisterState register={register} timeZone={store.timeZone} /> },
              { head: "Journal entries", cell: (register) => register.lastSeq.toLocaleString("en-US"), isNumber: true },
              {
                head: "Actions",
                cell: (register) => (
                  <div className="actions">
                    <button
                      type="button"
                      aria-label={`New code: ${register.name}`}
                      disabled={issueCode.isPending}
                      onClick={() => issueCode.mutate(register.registerId)}
                    >
                      New code
                    </button>
                    {register.enrolled && (
                      <button type="button" aria-label={`Lock out: ${register.name}`} onClick={() => setLost(register)}>
                        Lock out
                      </button>
                    )}
                  </div>
                ),
              },
            ]}
          />
        )}
      </Loaded>
      {lost && <LockOutDialog register={lost} close={() => setLost(undefined)} />}
      {isAdding && (
        <RegisterDialog
          storeId={store.storeId}
          close={() => setAdding(false)}
          done={(issued) => {
            setAdding(false);
            setCode(issued);
          }}
        />
      )}
      {code && <CodeDialog code={code} timeZone={store.timeZone} close={() => setCode(undefined)} />}
    </section>
  );
}

function LockOutDialog({ register: { registerId, name }, close }: { register: RegisterInfo; close: () => void }) {
  const lockOut = useChange(
    () => answer(api.DELETE("/registers/{registerId}/token", { params: { path: { registerId } } })),
    { refreshes: [["registers"]], done: close },
  );
  return (
    <Confirmation title={`Lock out ${name}?`} close={close} change={lockOut} button="Lock it out">
      For a till that was lost or stolen. It can neither send nor ask for anything any more, and sales that it has not
      sent yet do not arrive. A new code lets a till in again.
    </Confirmation>
  );
}

const ONLINE_MILLIS = 2 * 60_000;

function RegisterState({ register, timeZone }: { register: RegisterInfo; timeZone: string }) {
  if (!register.enrolled) return <Status kind="quiet">Waits for a till</Status>;
  if (register.lastSeenAt === undefined) return <Status kind="quiet">Not seen yet</Status>;
  if (Date.now() - Date.parse(register.lastSeenAt) < ONLINE_MILLIS) return <Status kind="good">Online</Status>;
  return <Status kind="warning">Offline since {formatTime(register.lastSeenAt, timeZone)}</Status>;
}

function StoreDialog({ close }: { close: () => void }) {
  const add = useChange(
    (form: FormData) =>
      answer(
        api.POST("/stores", {
          body: {
            name: text(form, "name"),
            address: text(form, "address"),
            timeZone: text(form, "timeZone"),
            cashRounding: text(form, "cashRounding") as CashRounding,
          },
        }),
      ),
    { refreshes: [["stores"]], done: close },
  );
  return (
    <Dialog title="Add a store" close={close}>
      <Form change={add} button="Add">
        <Field label="Name" name="name" maxLength={100} required />
        <Field label="Address" name="address" maxLength={200} hint="As it stands on the receipts" required />
        <Choice label="Time zone" name="timeZone" defaultValue="America/New_York">
          {Intl.supportedValuesOf("timeZone").map((zone) => (
            <option key={zone}>{zone}</option>
          ))}
        </Choice>
        <Choice label="Cash" name="cashRounding">
          <option value="NONE">To the cent</option>
          <option value="NEAREST_NICKEL">Rounded to five cents</option>
        </Choice>
      </Form>
    </Dialog>
  );
}

type RegisterDialogProps = { storeId: string; close: () => void; done: (code: EnrolmentCode) => void };

function RegisterDialog({ storeId, close, done }: RegisterDialogProps) {
  const add = useChange(
    (form: FormData) => answer(api.POST("/registers", { body: { storeId, name: text(form, "name") } })),
    { refreshes: [["registers"]], done },
  );
  return (
    <Dialog title="Add a register" close={close}>
      <Form change={add} button="Add">
        <Field label="Name" name="name" maxLength={60} hint="Such as Front, or Till 2" required />
      </Form>
    </Dialog>
  );
}

function CodeDialog({ code, timeZone, close }: { code: EnrolmentCode; timeZone: string; close: () => void }) {
  return (
    <Dialog title={`Code for ${code.register.name}`} close={close}>
      <p>Type this into the till:</p>
      <p className="code">{code.code}</p>
      <p className="quiet">
        It works once, until {formatTime(code.expiresAt, timeZone)}, and is not shown again. A till that uses this
        register now goes on until the new one has signed in.
      </p>
    </Dialog>
  );
}

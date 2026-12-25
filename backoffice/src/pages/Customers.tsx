import { useMutation } from "@tanstack/react-query";
import { answer, api } from "../api/client";
import type { Member } from "../api/office";
import { Field, Form, text, useChange } from "../ui/Form";
import { ErrorMessage } from "../ui/Loaded";
import { Page } from "../ui/Page";
import { parsePhone } from "../values/phone";

export function Customers({ isOwner }: { isOwner: boolean }) {
  const find = useMutation({
    mutationFn: async (form: FormData) =>
      answer(api.POST("/members/lookup", { body: { phone: parsePhone(text(form, "phone")) } })),
  });
  const forget = useChange(
    ({ memberId }: Member) => answer(api.DELETE("/members/{memberId}", { params: { path: { memberId } } })),
    { refreshes: [], done: find.reset },
  );
  const member = find.data;
  return (
    <Page title="Customers">
      <p>Members of the loyalty programme, for when somebody asks what you keep about them.</p>
      <Form
        change={{
          ...find,
          mutate: (form) => {
            forget.reset();
            find.mutate(form);
          },
        }}
        button="Find"
      >
        <Field label="Phone number" name="phone" type="tel" autoComplete="off" required />
      </Form>
      {member && (
        <section className="card" aria-label={member.name}>
          <h2>{member.name}</h2>
          <p>
            {member.points.toLocaleString("en-US")} points. Nothing else is kept but the phone number, and which sales
            were theirs.
          </p>
          {isOwner ? (
            <button type="button" disabled={forget.isPending} onClick={() => forget.mutate(member)}>
              Forget this customer
            </button>
          ) : (
            <p className="quiet">An owner can have this customer forgotten.</p>
          )}
        </section>
      )}
      <div role="alert">
        <ErrorMessage error={forget.error} />
      </div>
      {forget.isSuccess && (
        <p role="status" className="notice good">
          Name and phone number are gone. The sales stay, without a person.
        </p>
      )}
    </Page>
  );
}

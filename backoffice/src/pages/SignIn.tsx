import { useQueryClient } from "@tanstack/react-query";
import { answer, api } from "../api/client";
import { sessionQuery } from "../api/queries";
import { Field, Form, text, useChange } from "../ui/Form";
import { Page } from "../ui/Page";

export function SignIn() {
  const queries = useQueryClient();
  const signIn = useChange(
    (form: FormData) =>
      // The password goes as it was typed: a space at its end may belong to it.
      answer(
        api.POST("/session", { body: { email: text(form, "email"), password: String(form.get("password") ?? "") } }),
      ),
    { refreshes: [], done: (user) => queries.setQueryData(sessionQuery.queryKey, user) },
  );
  return (
    <main className="narrow">
      <Page title="Sign in">
        <Form change={signIn} button="Sign in">
          <Field label="E-mail address" name="email" type="email" autoComplete="username" required />
          <Field label="Password" name="password" type="password" autoComplete="current-password" required />
        </Form>
        <p className="quiet">
          Forgotten your password? Ask an owner of your account to invite you again: that lets you choose a new one.
        </p>
      </Page>
    </main>
  );
}

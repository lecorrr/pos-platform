import { useQuery } from "@tanstack/react-query";
import { Link, useParams } from "react-router";
import { answer, api } from "../api/client";
import { Field, Form, useChange } from "../ui/Form";
import { Loaded } from "../ui/Loaded";
import { Page } from "../ui/Page";

const SHORTEST_PASSWORD = 15;

export function InvitationPage() {
  const { token = "" } = useParams();
  const params = { path: { token } };
  const invitation = useQuery({
    queryKey: ["invitation", token],
    queryFn: () => answer(api.GET("/invitations/{token}", { params })),
    // It works once. Asked again after it was accepted, the answer would be an error.
    staleTime: Number.POSITIVE_INFINITY,
  });
  const accept = useChange(
    async (form: FormData) => {
      const password = String(form.get("password") ?? "");
      if (password !== form.get("repeated")) throw new Error("The two passwords are not the same");
      return answer(api.POST("/invitations/{token}", { params, body: { password } }));
    },
    { refreshes: [] },
  );
  return (
    <main className="narrow">
      <Page title="Welcome">
        {accept.isSuccess ? (
          <p role="status">
            Your password is set. <Link to="/">Sign in</Link>
          </p>
        ) : (
          <Loaded query={invitation}>
            {({ email, merchantName }) => (
              <>
                <p>
                  You are invited to the back office of <strong>{merchantName}</strong>. Choose a password for{" "}
                  <strong>{email}</strong>.
                </p>
                <Form change={accept} button="Set password">
                  {/* For password managers, which would not know otherwise whose password this is. */}
                  <input type="email" autoComplete="username" value={email} readOnly hidden />
                  <Field
                    label="Password"
                    name="password"
                    type="password"
                    autoComplete="new-password"
                    minLength={SHORTEST_PASSWORD}
                    maxLength={200}
                    hint={`At least ${SHORTEST_PASSWORD} characters. Four or five words are easy to remember.`}
                    required
                  />
                  <Field label="Once more" name="repeated" type="password" autoComplete="new-password" required />
                </Form>
              </>
            )}
          </Loaded>
        )}
      </Page>
    </main>
  );
}

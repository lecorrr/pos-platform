import { useQuery } from "@tanstack/react-query";
import { useState } from "react";
import { answer, api } from "../api/client";
import type { CurrentUser, InvitationRequest, IssuedInvitation, Role, User } from "../api/office";
import { Confirmation, Dialog } from "../ui/Dialog";
import { Choice, Field, Form, text, useChange } from "../ui/Form";
import { ErrorMessage, Loaded } from "../ui/Loaded";
import { Page } from "../ui/Page";
import { Status } from "../ui/Status";
import { Table } from "../ui/Table";
import { formatTime } from "../values/time";

const roleNames: Record<Role, string> = { OWNER: "Owner", MANAGER: "Manager" };

const invite = (body: InvitationRequest) => answer(api.POST("/users", { body }));

export function Users({ me }: { me: CurrentUser }) {
  const [isInviting, setInviting] = useState(false);
  const [issued, setIssued] = useState<IssuedInvitation>();
  const [leaving, setLeaving] = useState<User>();
  const users = useQuery({ queryKey: ["users"], queryFn: () => answer(api.GET("/users")) });
  const inviteAgain = useChange(({ email, name, role }: User) => invite({ email, name, role }), {
    refreshes: [["users"]],
    done: setIssued,
  });
  return (
    <Page
      title="Users"
      actions={
        <button type="button" className="main" onClick={() => setInviting(true)}>
          Invite somebody
        </button>
      }
    >
      <p>
        Managers run the shops. Only owners invite and remove people, add stores, set taxes and have customers
        forgotten.
      </p>
      <div role="alert">
        <ErrorMessage error={inviteAgain.error} />
      </div>
      <Loaded query={users}>
        {(rows) => (
          <Table
            caption="Users"
            rows={rows}
            rowKey={(user) => user.userId}
            empty="Nobody"
            columns={[
              { head: "Name", cell: (user) => user.name },
              { head: "E-mail address", cell: (user) => user.email },
              { head: "Role", cell: (user) => roleNames[user.role] },
              {
                head: "State",
                cell: (user) =>
                  user.signedUp ? <Status kind="good">Active</Status> : <Status kind="quiet">Invited</Status>,
              },
              {
                head: "Actions",
                cell: (user) => (
                  <div className="actions">
                    <button
                      type="button"
                      aria-label={`New password: ${user.name}`}
                      disabled={inviteAgain.isPending}
                      onClick={() => inviteAgain.mutate(user)}
                    >
                      New password
                    </button>
                    {user.userId !== me.userId && (
                      <button type="button" aria-label={`Remove: ${user.name}`} onClick={() => setLeaving(user)}>
                        Remove
                      </button>
                    )}
                  </div>
                ),
              },
            ]}
          />
        )}
      </Loaded>
      {isInviting && (
        <InviteDialog
          close={() => setInviting(false)}
          done={(invitation) => {
            setInviting(false);
            setIssued(invitation);
          }}
        />
      )}
      {leaving && <RemoveDialog user={leaving} close={() => setLeaving(undefined)} />}
      {issued && <IssuedDialog issued={issued} close={() => setIssued(undefined)} />}
    </Page>
  );
}

function RemoveDialog({ user: { userId, name }, close }: { user: User; close: () => void }) {
  const remove = useChange(() => answer(api.DELETE("/users/{userId}", { params: { path: { userId } } })), {
    refreshes: [["users"]],
    done: close,
  });
  return (
    <Confirmation title={`Remove ${name}?`} close={close} change={remove} button="Remove">
      They are signed out everywhere at once, and cannot sign in any more. What they did stays on record.
    </Confirmation>
  );
}

function InviteDialog({ close, done }: { close: () => void; done: (invitation: IssuedInvitation) => void }) {
  const send = useChange(
    (form: FormData) =>
      invite({ email: text(form, "email"), name: text(form, "name"), role: text(form, "role") as Role }),
    { refreshes: [["users"]], done },
  );
  return (
    <Dialog title="Invite somebody" close={close}>
      <Form change={send} button="Invite">
        <Field label="Name" name="name" maxLength={100} required />
        <Field label="E-mail address" name="email" type="email" maxLength={254} required />
        <Choice label="Role" name="role" defaultValue="MANAGER">
          <option value="MANAGER">{roleNames.MANAGER}</option>
          <option value="OWNER">{roleNames.OWNER}</option>
        </Choice>
      </Form>
    </Dialog>
  );
}

function IssuedDialog({ issued: { user, token, expiresAt }, close }: { issued: IssuedInvitation; close: () => void }) {
  return (
    <Dialog title={`Invitation for ${user.name}`} close={close}>
      <Field
        label="Send this address to them"
        value={`${window.location.origin}/invitation/${token}`}
        hint={`It works once, until ${formatTime(expiresAt, undefined)}, and is not shown again.`}
        onFocus={(event) => event.target.select()}
        readOnly
      />
    </Dialog>
  );
}

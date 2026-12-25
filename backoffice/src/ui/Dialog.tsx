import { type ReactNode, useEffect, useId, useRef } from "react";
import { type Change, Form } from "./Form";

type DialogProps = { title: string; close: () => void; children: ReactNode };

/** The browser keeps the focus inside, closes it with Escape, and gives the focus back. */
export function Dialog({ title, close, children }: DialogProps) {
  const dialog = useRef<HTMLDialogElement>(null);
  const heading = useId();
  useEffect(() => dialog.current?.showModal(), []);
  return (
    <dialog ref={dialog} aria-labelledby={heading} onClose={close}>
      <header>
        <h2 id={heading}>{title}</h2>
        <button type="button" aria-label="Close" onClick={() => dialog.current?.close()}>
          ✕
        </button>
      </header>
      {children}
    </dialog>
  );
}

type ConfirmationProps = DialogProps & { change: Change; button: string };

/** Asks once more, and says what will happen. */
export function Confirmation({ title, close, change, button, children }: ConfirmationProps) {
  return (
    <Dialog title={title} close={close}>
      <Form change={change} button={button}>
        <p>{children}</p>
      </Form>
    </Dialog>
  );
}

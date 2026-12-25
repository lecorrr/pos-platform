import { type QueryKey, useMutation, useQueryClient } from "@tanstack/react-query";
import { type InputHTMLAttributes, type ReactNode, type SelectHTMLAttributes, useId } from "react";
import { ErrorMessage } from "./Loaded";

/** What was typed into a field, without the spaces around it. */
export const text = (form: FormData, name: string) => String(form.get(name) ?? "").trim();

type FieldProps = InputHTMLAttributes<HTMLInputElement> & { label: string; hint?: string };

export function Field({ label, hint, ...input }: FieldProps) {
  const id = useId();
  return (
    <div className="field">
      <label htmlFor={id}>{label}</label>
      <input id={id} aria-describedby={hint && `${id}-hint`} title={hint} {...input} />
      {hint && <small id={`${id}-hint`}>{hint}</small>}
    </div>
  );
}

type ChoiceProps = SelectHTMLAttributes<HTMLSelectElement> & { label: string };

export function Choice({ label, children, ...select }: ChoiceProps) {
  const id = useId();
  return (
    <div className="field">
      <label htmlFor={id}>{label}</label>
      <select id={id} {...select}>
        {children}
      </select>
    </div>
  );
}

/** Something that changes data, and what has to be loaded again afterwards. */
export function useChange<Input, Output>(
  change: (input: Input) => Promise<Output>,
  options: { refreshes: QueryKey[]; done?: (output: Output) => void },
) {
  const queries = useQueryClient();
  return useMutation({
    mutationFn: change,
    onSuccess: async (output) => {
      await Promise.all(options.refreshes.map((queryKey) => queries.invalidateQueries({ queryKey })));
      options.done?.(output);
    },
  });
}

/** A change that a form starts, such as the result of useChange. */
export type Change = { mutate: (form: FormData) => void; isPending: boolean; error: Error | null };

type FormProps = {
  change: Change;
  button: string;
  /** False while something that people choose from is still on its way. */
  isReady?: boolean;
  children: ReactNode;
};

/** The browser checks the fields, with the same rules as the contract. The API has the last word. */
export function Form({ change, button, isReady = true, children }: FormProps) {
  return (
    <form
      onSubmit={(event) => {
        event.preventDefault();
        change.mutate(new FormData(event.currentTarget));
      }}
    >
      {children}
      <div role="alert">
        <ErrorMessage error={change.error} />
      </div>
      <button type="submit" className="main" disabled={!isReady || change.isPending}>
        {button}
      </button>
    </form>
  );
}

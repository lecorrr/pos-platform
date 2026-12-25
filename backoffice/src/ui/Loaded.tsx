import type { UseQueryResult } from "@tanstack/react-query";
import type { ReactNode } from "react";

export function ErrorMessage({ error }: { error: Error | null }) {
  return error && <p className="notice bad">{error.message}</p>;
}

type LoadedProps<T> = { query: UseQueryResult<T>; children: (data: T) => ReactNode };

/** What a query brings: its data, or why there is none. New data replaces the old in place, without a flicker. */
export function Loaded<T>({ query, children }: LoadedProps<T>) {
  return (
    <>
      {query.error && (
        <div role="alert">
          <ErrorMessage error={query.error} />
          <button type="button" onClick={() => query.refetch()}>
            Try again
          </button>
        </div>
      )}
      {query.isPending && <p role="status">Loading…</p>}
      {query.data !== undefined && (
        <div className={query.isPlaceholderData ? "outdated" : undefined}>{children(query.data)}</div>
      )}
    </>
  );
}

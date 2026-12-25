import type { InfiniteData, UseInfiniteQueryResult } from "@tanstack/react-query";
import { ErrorMessage } from "./Loaded";
import { type Column, Table } from "./Table";

type PagedTableProps<Row> = {
  caption: string;
  pages: UseInfiniteQueryResult<InfiniteData<{ items: Row[] }>>;
  columns: Column<Row>[];
  rowKey: (row: Row) => string;
  empty: string;
};

/** A table that grows by a page at a time. */
export function PagedTable<Row>({ pages, ...table }: PagedTableProps<Row>) {
  return (
    <>
      <div role="alert">
        <ErrorMessage error={pages.error} />
      </div>
      {pages.isPending && <p role="status">Loading…</p>}
      {pages.data && (
        <div className={pages.isPlaceholderData ? "outdated" : undefined}>
          <Table {...table} rows={pages.data.pages.flatMap((page) => page.items)} />
        </div>
      )}
      {pages.hasNextPage && (
        <button type="button" disabled={pages.isFetchingNextPage} onClick={() => pages.fetchNextPage()}>
          Show more
        </button>
      )}
    </>
  );
}

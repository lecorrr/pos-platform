import { keepPreviousData, useInfiniteQuery } from "@tanstack/react-query";

type ApiPage<Item> = { items: Item[]; next?: string };

/** A list that comes in pages. Each one starts after the last item of the one before, see the contract. */
export function usePages<Item, Page extends ApiPage<Item>>(
  queryKey: readonly unknown[],
  fetchPage: (after: string | undefined) => Promise<Page>,
) {
  return useInfiniteQuery({
    queryKey,
    queryFn: ({ pageParam }) => fetchPage(pageParam),
    initialPageParam: undefined as string | undefined,
    getNextPageParam: (page) => page.next,
    placeholderData: keepPreviousData,
  });
}

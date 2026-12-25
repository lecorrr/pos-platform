import { keepPreviousData, useInfiniteQuery } from "@tanstack/react-query";

type ApiPage<Item> = { items: Item[]; next?: string };

/** A list that comes in pages. Each one starts after the last item of the one before, see the contract. */
export function usePages<Item, Page extends ApiPage<Item>>(
  queryKey: readonly unknown[],
  fetchPage: (after: string | undefined) => Promise<Page>,
  options: { asksAgain?: (item: Item) => boolean } = {},
) {
  return useInfiniteQuery({
    queryKey,
    queryFn: ({ pageParam }) => fetchPage(pageParam),
    initialPageParam: undefined as string | undefined,
    getNextPageParam: (page) => page.next,
    placeholderData: keepPreviousData,
    refetchInterval: ({ state }) =>
      state.data?.pages.some((page) => page.items.some((item) => options.asksAgain?.(item))) ? 2_000 : false,
  });
}

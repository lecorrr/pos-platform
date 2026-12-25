import { queryOptions, useQuery } from "@tanstack/react-query";
import { answer, api, isSignedOut } from "./client";

/** Who is signed in, or null. */
export const sessionQuery = queryOptions({
  queryKey: ["session"],
  queryFn: () =>
    answer(api.GET("/session")).catch((error) => {
      if (isSignedOut(error)) return null;
      throw error;
    }),
  staleTime: Number.POSITIVE_INFINITY,
});

export const storesQuery = queryOptions({ queryKey: ["stores"], queryFn: () => answer(api.GET("/stores")) });

export const registersQuery = queryOptions({ queryKey: ["registers"], queryFn: () => answer(api.GET("/registers")) });

/** Names and time zones for the ids that everything else refers to. */
export function usePlaces() {
  const stores = useQuery(storesQuery).data ?? [];
  const registers = useQuery(registersQuery).data ?? [];
  const store = (storeId: string | undefined) => stores.find((each) => each.storeId === storeId);
  return {
    stores,
    timeZones: stores.map((each) => each.timeZone),
    timeZone: (storeId: string | undefined) => store(storeId)?.timeZone,
    storeName: (storeId: string | undefined) => store(storeId)?.name ?? "",
    registerName: (registerId: string | undefined) =>
      registers.find((each) => each.registerId === registerId)?.name ?? "",
  };
}

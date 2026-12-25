import { queryOptions } from "@tanstack/react-query";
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

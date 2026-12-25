import createClient, { type Middleware } from "openapi-fetch";
import type { Problem, paths } from "./office";

/** An answer that says why something was not done. Its text is written for people. */
export class ApiError extends Error {
  readonly status: number;
  readonly code: string;

  constructor(status: number, problem: Partial<Problem> | undefined) {
    super(problem?.detail ?? `The server has a problem of its own (${status}). Please try again in a minute.`);
    this.name = "ApiError";
    this.status = status;
    this.code = problem?.code ?? "unknown";
  }
}

export const isSignedOut = (error: unknown) => error instanceof ApiError && error.code === "not-signed-in";

export function cookie(name: string, cookies = document.cookie): string | undefined {
  const start = `${name}=`;
  const found = cookies.split("; ").find((each) => each.startsWith(start));
  return found === undefined ? undefined : decodeURIComponent(found.slice(start.length));
}

/**
 * Every change repeats the value of a cookie in a header. A page of somebody else can make the browser send our
 * cookies, but it cannot read them.
 */
const protectChanges: Middleware = {
  onRequest({ request }) {
    const token = cookie("XSRF-TOKEN");
    if (request.method !== "GET" && token !== undefined) request.headers.set("X-XSRF-TOKEN", token);
  },
};

export const api = createClient<paths>({ baseUrl: "/api/office/v1" });
api.use(protectChanges);

type Outcome<T> = { data?: T; error?: unknown; response: Response };

/** What the API answered, or an ApiError. */
export async function answer<T>(call: Promise<Outcome<T>>): Promise<T> {
  const { data, error, response } = await call;
  if (!response.ok) throw new ApiError(response.status, typeof error === "object" ? (error ?? undefined) : undefined);
  return data as T;
}

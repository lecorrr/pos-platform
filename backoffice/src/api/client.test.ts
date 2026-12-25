import { afterEach, expect, test, vi } from "vitest";
import { type ApiError, answer, api, cookie, isSignedOut } from "./client";

const sent: Request[] = [];

function theServerSays(status: number, body: string) {
  vi.stubGlobal("location", { origin: "http://pos.example.com" });
  vi.stubGlobal("document", { cookie: "theme=dark; XSRF-TOKEN=abc%3D" });
  return vi.fn(async (request: Request) => {
    sent.push(request);
    return new Response(status === 204 ? null : body, { status });
  });
}

afterEach(() => {
  sent.length = 0;
  vi.unstubAllGlobals();
});

const call = (fetch: (request: Request) => Promise<Response>) =>
  answer(api.DELETE("/session", { baseUrl: "http://pos.example.com/api/office/v1", fetch }));

test("a change carries the token of the cookie", async () => {
  await call(theServerSays(204, ""));

  expect(sent[0]?.headers.get("X-XSRF-TOKEN")).toBe("abc=");
});

test("a refusal says why", async () => {
  const refusal = JSON.stringify({ status: 401, code: "not-signed-in", detail: "Please sign in" });

  const error: ApiError = await call(theServerSays(401, refusal)).catch((thrown) => thrown);

  expect(error.message).toBe("Please sign in");
  expect(isSignedOut(error)).toBe(true);
});

test("an error page of a proxy is no reason to show HTML", async () => {
  const error: ApiError = await call(theServerSays(502, "<html>Bad gateway</html>")).catch((thrown) => thrown);

  expect(error.message).toContain("(502)");
  expect(isSignedOut(error)).toBe(false);
});

test("a cookie is found by its whole name", () => {
  expect(cookie("TOKEN", "XSRF-TOKEN=a; TOKEN=b")).toBe("b");
  expect(cookie("TOKEN", "XSRF-TOKEN=a")).toBeUndefined();
});

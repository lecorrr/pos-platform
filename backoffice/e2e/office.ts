import { type Browser, test as base, expect, type Page } from "@playwright/test";

const { POS_EMAIL: email = "", POS_PASSWORD: password = "" } = process.env;

export async function signIn(page: Page, who = { email, password }) {
  await page.goto("/");
  await page.getByLabel("E-mail address").fill(who.email);
  await page.getByLabel("Password").fill(who.password);
  await page.getByRole("button", { name: "Sign in" }).click();
  await expect(page.getByRole("navigation")).toBeVisible();
}

/** What nobody sees in the page, such as a script that the security policy stopped, fails the test as well. */
function failOnErrors(page: Page): string[] {
  const errors: string[] = [];
  page.on("pageerror", (error) => errors.push(error.message));
  page.on("console", (message) => {
    // The browser logs every refusal of the API. Which ones there are is what the tests themselves are about.
    if (message.type() === "error" && !/status of 4\d\d/.test(message.text())) errors.push(message.text());
  });
  return errors;
}

/** Tests get a page where the owner is signed in already. */
export const test = base.extend<{ page: Page; strangersPage: Page }>({
  page: async ({ page }, use) => {
    const errors = failOnErrors(page);
    await signIn(page);
    await use(page);
    expect(errors).toEqual([]);
  },
  /** Another browser, in which nobody is signed in. */
  strangersPage: async ({ browser, baseURL }: { browser: Browser; baseURL: string | undefined }, use) => {
    const context = await browser.newContext({ baseURL });
    await use(await context.newPage());
    await context.close();
  },
});

export { expect };

/** A name that no other run has used. */
export const unique = (name: string) => `${name} ${Date.now().toString(36)}`;

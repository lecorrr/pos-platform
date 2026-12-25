import AxeBuilder from "@axe-core/playwright";
import type { Page } from "@playwright/test";
import { expect, test } from "./office";

/** Without the overview, which is there after signing in. */
const pages = [
  "Sales",
  "Shifts",
  "Stores",
  "Products",
  "Promotions",
  "Discrepancies",
  "Settlements",
  "Sales tax",
  "Customers",
  "Users",
];

for (const colorScheme of ["light", "dark"] as const) {
  test(`everybody can read and use the pages, ${colorScheme}`, async ({ page }) => {
    const barriers = async (where: string, part = "body") => {
      await expect(page.getByText("Loading…")).toHaveCount(0);
      const { violations } = await new AxeBuilder({ page }).include(part).analyze();
      const found = violations.flatMap(({ id, nodes }) => nodes.map(({ html }) => `${id}: ${html}`));
      expect.soft(found, where).toEqual([]);
    };
    await page.emulateMedia({ colorScheme });
    await barriers("Overview");
    for (const name of pages) {
      await openPage(page, name);
      await expect(page.getByRole("heading", { level: 1, name })).toBeFocused();
      await barriers(name);
    }
    await openPage(page, "Products");
    await page.getByRole("button", { name: "Add a product" }).click();
    await barriers("Dialog", "dialog");
  });
}

const openPage = (page: Page, name: string) =>
  page
    .getByRole("navigation")
    .getByRole("link", { name, exact: name !== "Discrepancies" })
    .click();

test("a phone shows all of it, without scrolling sideways", async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 });
  for (const name of pages) {
    await openPage(page, name);
    await expect(page.getByRole("heading", { level: 1, name })).toBeVisible();
    await expect(page.getByText("Loading…")).toHaveCount(0);
    const tooWide = await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth);
    expect.soft(tooWide, name).toBeLessThanOrEqual(0);
  }
});

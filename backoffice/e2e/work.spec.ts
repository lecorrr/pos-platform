import { expect, signIn, test, unique } from "./office";

test("the chart, its table and the figures say the same", async ({ page }) => {
  const figure = page.getByText("Net sales", { exact: true }).first().locator("xpath=following-sibling::dd/strong");
  const total = await figure.innerText();
  const chart = page.getByRole("slider", { name: "Net sales per day" });
  await chart.focus();
  await page.keyboard.press("End");
  await expect(chart).toHaveAttribute("aria-valuetext", /, 202\d: \$[\d,.]+$/);

  await page.getByText("Show the numbers").click();
  const cells = page.getByRole("table", { name: "Net sales per day" }).locator("tbody td:last-child");
  const cents = (await cells.allInnerTexts()).map((text) => Math.round(Number(text.replace(/[$,]/g, "")) * 100));

  expect(cents).toHaveLength(30);
  expect(cents.reduce((sum, each) => sum + each, 0)).toBe(Math.round(Number(total.replace(/[$,]/g, "")) * 100));
});

test("a sale shows what was bought, and has a receipt", async ({ page }) => {
  await page.getByRole("link", { name: "Sales", exact: true }).click();
  await page.getByRole("table").getByRole("link").first().click();

  await expect(page.getByRole("table", { name: "What was sold" })).toContainText("Total");
  const [receipt] = await Promise.all([
    page.waitForEvent("popup"),
    page.getByRole("link", { name: "Receipt of the customer" }).click(),
  ]);
  // With a lot to do it comes later. Until then a page asks the customer to open it again.
  await expect(async () => {
    if (await receipt.getByRole("heading", { name: "on its way" }).isVisible()) await receipt.reload();
    await expect(receipt.getByRole("rowheader", { name: "Total", exact: true })).toBeVisible({ timeout: 2_000 });
  }).toPass();
});

test("a product gets a price and a promotion, and is no longer sold", async ({ page }) => {
  // On a slow connection the tax categories come last. Whoever is quicker must not end up with an empty choice.
  await page.route("**/taxes", async (route) => {
    await new Promise((resolve) => setTimeout(resolve, 2_000));
    await route.continue();
  });
  const name = unique("Teapot");
  await page.getByRole("link", { name: "Products" }).click();
  await page.getByRole("button", { name: "Add a product" }).click();
  await page.getByLabel("Name").fill(name);
  await page.getByLabel("SKU").fill(name.replace(" ", "-"));
  await page.getByLabel("Price").fill("29.95");
  await page.getByRole("button", { name: "Save" }).click();
  await page.getByLabel("Search").fill(name);
  await expect(page.getByRole("row", { name })).toContainText("$29.95");

  await page.getByRole("button", { name: `Change: ${name}` }).click();
  await page.getByLabel("Price").fill("24.5");
  await page.getByRole("button", { name: "Save" }).click();
  await expect(page.getByRole("row", { name })).toContainText("$24.50");

  await page.getByRole("button", { name: `Promote: ${name}` }).click();
  await page.getByLabel("Name on the receipt").fill("Two for tea");
  await page.getByLabel("Kind").selectOption("Several for one price");
  await page.getByLabel("How many").fill("2");
  await page.getByLabel("Price for all of them").fill("40");
  await page.getByRole("button", { name: "Start now" }).click();
  await expect(page.getByRole("dialog")).toBeHidden();
  await page.getByRole("link", { name: "Promotions" }).click();
  await expect(page.getByRole("row", { name })).toContainText("2 for $40.00");

  await page.goBack();
  await page.getByLabel("Search").fill(name);
  await page.getByRole("button", { name: `Stop selling: ${name}` }).click();
  await page.getByRole("button", { name: "Stop selling it" }).click();
  await expect(page.getByText(`Nothing is called ${name}.`)).toBeVisible();
  await page.getByRole("link", { name: "Promotions" }).click();
  await expect(page.getByRole("heading", { name: "Promotions" })).toBeVisible();
  await expect(page.getByRole("row", { name })).toBeHidden();
});

test("a settlement file is compared with the tills, and somebody looks at what is odd", async ({ page }) => {
  const reference = unique("lost").replace(" ", "-");
  // A day long ago, so that the payments of the shops do not count as missing.
  const file = `processor_ref,settled_on,amount,fee\n${reference},2020-01-02,12.34,0.40\n`;
  await page.getByRole("link", { name: "Settlements" }).click();
  await page
    .getByLabel("Settlement file")
    .setInputFiles({ name: `${reference}.csv`, mimeType: "text/csv", buffer: Buffer.from(file) });
  await page.getByRole("button", { name: "Upload" }).click();
  const row = page.getByRole("row", { name: reference });
  await expect(row).toContainText("Compared", { timeout: 30_000 });
  await expect(row).toContainText("$12.34");

  await page.getByRole("link", { name: "Discrepancies" }).click();
  await page.getByRole("row", { name: reference }).getByRole("button", { name: "Close" }).click();
  await page.getByLabel("What was the matter?").fill("A test of the terminal");
  await page.getByRole("button", { name: "Close it" }).click();
  await expect(page.getByRole("row", { name: reference })).toBeHidden();
  await page.getByLabel("Show").selectOption("All");
  await expect(page.getByRole("row", { name: reference })).toContainText("A test of the terminal");
});

test("a new store gets taxes and a register", async ({ page }) => {
  const name = unique("Queens");
  await page.getByRole("link", { name: "Stores" }).click();
  await page.getByRole("button", { name: "Add a store" }).click();
  await page.getByLabel("Name").fill(name);
  await page.getByLabel("Address").fill("37-10 30th St, Queens, NY 11101");
  await page.getByRole("button", { name: "Add", exact: true }).click();

  const store = page.getByRole("region", { name, exact: true });
  await store.getByRole("link", { name: "Taxes" }).click();
  await expect(page.getByRole("heading", { name: `Taxes of ${name}` })).toBeVisible();
  const general = page.getByRole("group", { name: "general" });
  await general.getByRole("button", { name: "Add a rate" }).click();
  await general.getByLabel("Jurisdiction").fill("New York State");
  await general.getByLabel("Rate").fill("4%");
  await page.getByRole("button", { name: "Save the rates" }).click();
  await expect(page.getByText("The tills get the new rates now")).toBeVisible();
  await page.reload();
  await expect(general.getByLabel("Rate")).toHaveValue("4%");

  await page.getByRole("link", { name: "Stores" }).click();
  await store.getByRole("button", { name: "Add a register" }).click();
  await page.getByLabel("Name").fill("Front");
  await page.getByRole("button", { name: "Add", exact: true }).click();
  await expect(page.getByRole("dialog")).toContainText("Type this into the till");
  await page.getByRole("button", { name: "Close" }).click();
  await expect(store.getByRole("row", { name: "Front" })).toContainText("Waits for a till");
});

test("a manager comes and goes", async ({ page, strangersPage: theirs }) => {
  const manager = { email: `${unique("max").replace(" ", "-")}@example.com`, password: "tea at five with seven owls" };
  await page.getByRole("link", { name: "Users" }).click();
  await page.getByRole("button", { name: "Invite somebody" }).click();
  await page.getByLabel("Name").fill("Max");
  await page.getByLabel("E-mail address").fill(manager.email);
  await page.getByRole("button", { name: "Invite", exact: true }).click();
  const address = await page.getByLabel("Send this address to them").inputValue();
  await page.getByRole("button", { name: "Close" }).click();

  await theirs.goto(address);
  await theirs.getByLabel("Password").fill(manager.password);
  await theirs.getByLabel("Once more").fill(manager.password);
  await theirs.getByRole("button", { name: "Set password" }).click();
  await theirs.getByRole("link", { name: "Sign in" }).click();
  await signIn(theirs, manager);

  await expect(theirs.getByRole("link", { name: "Products" })).toBeVisible();
  await expect(theirs.getByRole("link", { name: "Users" })).toBeHidden();
  await theirs.goto("/users");
  await expect(theirs.getByRole("alert").getByText("owner")).toBeVisible();

  await page.getByRole("row", { name: manager.email }).getByRole("button", { name: "Remove" }).click();
  await page.getByRole("dialog").getByRole("button", { name: "Remove" }).click();
  await expect(page.getByRole("row", { name: manager.email })).toBeHidden();
  await theirs.goto("/sales");
  await expect(theirs.getByRole("button", { name: "Sign in" })).toBeVisible();
});

test("whoever signs out leaves nothing behind", async ({ page }) => {
  await page.getByRole("link", { name: "Sales", exact: true }).click();
  await expect(page.getByRole("table")).toBeVisible();

  await page.getByRole("button", { name: "Sign out" }).click();

  await expect(page.getByRole("heading", { name: "Sign in" })).toBeVisible();
  await page.goBack();
  await expect(page.getByRole("table")).toBeHidden();
  await page.getByLabel("E-mail address").fill("nobody@example.com");
  await page.getByLabel("Password").fill("wrong");
  await page.getByRole("button", { name: "Sign in" }).click();
  await expect(page.getByRole("alert")).not.toBeEmpty();
});

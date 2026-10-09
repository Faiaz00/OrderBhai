import { expect, test } from "@playwright/test";

const shopId = "10000000-0000-0000-0000-000000000001";

test("local seller can sign up and manage products, customers, and orders", async ({ page }) => {
  const apiErrors: string[] = [];
  const products: Record<string, unknown>[] = [];
  const customers: Record<string, unknown>[] = [];
  const orders: Record<string, unknown>[] = [];
  let createdOrderBody: Record<string, unknown> | null = null;
  page.on("response", (response) => {
    if (response.url().includes("/api/v1/") && response.status() >= 500) {
      apiErrors.push(`${response.status()} ${response.url()}`);
    }
  });

  await page.route("**/api/v1/**", async (route) => {
    const request = route.request();
    const url = new URL(request.url());
    const method = request.method();
    const requestedShop = request.headers()["x-shop-id"];
    if (requestedShop && requestedShop !== shopId) {
      await route.fulfill({ status: 403, json: { code: "SHOP_ACCESS_DENIED", message: "Forbidden" } });
      return;
    }

    if (["/api/v1/auth/local/register", "/api/v1/auth/local/login"].includes(url.pathname) && method === "POST") {
      await route.fulfill({
        status: 200,
        json: { token: "local-e2e-session", expiresAt: Date.now() / 1000 + 43_200, uid: "local:e2e", email: "seller@example.com", name: "Test Seller" },
      });
      return;
    }
    if (url.pathname === "/api/v1/shops" && method === "GET") {
      await route.fulfill({ json: [{ id: shopId, name: "Automation Shop", role: "OWNER" }] });
      return;
    }
    if (url.pathname === "/api/v1/products" && method === "GET") {
      await route.fulfill({ json: products });
      return;
    }
    if (url.pathname === "/api/v1/products" && method === "POST") {
      const body = request.postDataJSON();
      const product = {
        id: "product-1", name: body.name, sku: body.sku,
        selling_price_paisa: body.sellingPricePaisa, cost_price_paisa: body.costPricePaisa,
        stock: body.stock, low_stock_threshold: body.lowStockThreshold, photo_url: null,
      };
      products.push(product);
      await route.fulfill({ status: 201, json: product });
      return;
    }
    if (url.pathname === "/api/v1/customers" && method === "GET") {
      await route.fulfill({ json: customers });
      return;
    }
    if (url.pathname === "/api/v1/customers" && method === "POST") {
      const body = request.postDataJSON();
      const customer = { id: "customer-1", name: body.name, phone: "+8801712345678", address: body.address };
      customers.push(customer);
      await route.fulfill({ status: 201, json: customer });
      return;
    }
    if (url.pathname === "/api/v1/customers/risk") {
      await route.fulfill({ json: { label: "NEW", returnedOrders: 0, completedOrders: 0, returnRate: 0 } });
      return;
    }
    if (url.pathname === "/api/v1/orders" && method === "GET") {
      await route.fulfill({ json: { items: orders, total: orders.length } });
      return;
    }
    if (url.pathname === "/api/v1/orders" && method === "POST") {
      const body = request.postDataJSON();
      createdOrderBody = body;
      const order = {
        id: "order-1", status: "PENDING", subtotal_paisa: 1200,
        discount_paisa: body.discountPaisa, delivery_charge_paisa: body.deliveryChargePaisa,
        created_at: new Date().toISOString(), customer_name: body.customer.name,
        customer_phone: "+8801712345678",
      };
      orders.push(order);
      await route.fulfill({ status: 201, json: order });
      return;
    }
    if (url.pathname === "/api/v1/products/variants" && method === "GET") {
      await route.fulfill({ json: [] });
      return;
    }
    if (url.pathname === "/api/v1/reports/summary") {
      await route.fulfill({
        json: {
          today: { orders: 1, revenue_paisa: 125000, profit_paisa: 2539 },
          month: { orders: 1, revenue_paisa: 125000, profit_paisa: 2539 },
          statusCounts: {},
        },
      });
      return;
    }
    if (url.pathname === "/api/v1/billing/plan") {
      await route.fulfill({
        json: {
          plan: "FREE", planName: "Free", monthlyOrderLimit: 30,
          ordersUsed: 0, ordersRemaining: 30, warningThreshold: 25,
        },
      });
      return;
    }

    await route.fulfill({ status: 404, json: { code: "NOT_FOUND", message: `Unmocked request: ${method} ${url.pathname}` } });
  });

  await page.goto("/");
  await page.getByRole("button", { name: "New here? Create an account" }).click();
  await page.getByLabel("Name").fill("Test Seller");
  await page.getByLabel("Email").fill("seller@example.com");
  await page.getByLabel("Password").fill("local-password-123");
  await page.getByRole("button", { name: "Create account" }).click();
  await expect(page.getByRole("heading", { name: "Dashboard" })).toBeVisible();
  await expect(page.getByText("1,250.00").first()).toBeVisible();
  await expect(page.getByText("25.39").first()).toBeVisible();

  await page.getByRole("button", { name: "Products" }).click();
  await page.getByLabel("Name", { exact: true }).fill("Test Shirt");
  await page.getByLabel("SKU").fill("E2E-SHIRT");
  await page.getByLabel("Selling price (৳)").fill("12");
  await page.getByLabel("Cost price (৳)").fill("7");
  await page.getByLabel("Stock", { exact: true }).fill("8");
  await page.getByLabel("Low-stock threshold").fill("2");
  await page.getByRole("button", { name: "Add product" }).click();
  await expect(page.getByRole("cell", { name: "Test Shirt" })).toBeVisible();
  await expect(page.getByText("12.00 ৳")).toBeVisible();

  await page.getByRole("button", { name: "Customers" }).click();
  await page.getByLabel("Name", { exact: true }).fill("Test Customer");
  await page.getByLabel("Phone").fill("01712345678");
  await page.getByLabel("Address").fill("Dhaka");
  await page.getByRole("button", { name: "Add customer" }).click();
  await expect(page.getByRole("cell", { name: "Test Customer" })).toBeVisible();

  await page.getByRole("button", { name: "Orders" }).click();
  await page.getByRole("button", { name: "Enter manually instead" }).click();
  await page.getByLabel("Name", { exact: true }).fill("Test Customer");
  await page.getByLabel("Phone").fill("01712345678");
  await page.getByPlaceholder("Unmatched item or add another").fill("Test Shirt");
  await page.getByLabel("Quantity").fill("1");
  await page.getByLabel("Price (৳)").fill("12");
  await page.getByRole("button", { name: "Save" }).click();
  await expect(page.getByRole("button", { name: "Test Customer" })).toBeVisible();
  expect(createdOrderBody).not.toBeNull();
  expect((createdOrderBody?.items as Record<string, unknown>[])[0].unitPricePaisa).toBe(1200);

  await page.setViewportSize({ width: 360, height: 800 });
  await expect(page.getByRole("button", { name: "Sign out" })).toBeVisible();
  await page.getByRole("button", { name: "Sign out" }).click();
  await page.getByLabel("Email").fill("seller@example.com");
  await page.getByLabel("Password").fill("local-password-123");
  await page.getByRole("button", { name: "Sign in" }).click();
  await expect(page.getByRole("heading", { name: "Orders" })).toBeVisible();

  expect(apiErrors).toEqual([]);
});

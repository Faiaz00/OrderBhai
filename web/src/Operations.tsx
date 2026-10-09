import { useEffect, useState, type FormEvent } from "react";
import type { User } from "firebase/auth";
import { api, getActiveShop, localMode, setActiveShop, type Product, type Customer, type Shop } from "./lib/api";
import { formatPaisa, takaInputToPaisa } from "./lib/money";

type TeamMember = { id: string; email: string; display_name: string; role: string };
type Plan = { code: string; name: string; monthly_order_limit: number | null; monthly_price_paisa: number; seat_limit: number | null };
type AdSpend = { id: string; amount_paisa: number; spent_on: string; platform: string; notes: string | null };
type TrendData = {
  topProducts: { product_name: string; units: number; revenue_paisa: number }[];
  repeatCustomers: { name: string; phone: string; orders: number }[];
  returnsByMonth: { month_start: string; returned: number; completed: number }[];
};
type AdminShop = { id: string; name: string; suspended: boolean; plan: string; subscription_status: string; order_count: number };
type Notice = { error?: string; message?: string };

function download(filename: string, content: string, type: string) {
  const url = URL.createObjectURL(new Blob([content], { type }));
  const link = document.createElement("a");
  link.href = url;
  link.download = filename;
  link.click();
  URL.revokeObjectURL(url);
}

export function Operations({ user }: { user: User | null }) {
  const [team, setTeam] = useState<TeamMember[]>([]);
  const [plans, setPlans] = useState<Plan[]>([]);
  const [products, setProducts] = useState<Product[]>([]);
  const [customers, setCustomers] = useState<Customer[]>([]);
  const [adSpend, setAdSpend] = useState<AdSpend[]>([]);
  const [trend, setTrend] = useState<TrendData | null>(null);
  const [subscription, setSubscription] = useState<Record<string, string>>({});
  const [activeShop, setCurrentShop] = useState<Shop | null>(null);
  const [adminShops, setAdminShops] = useState<AdminShop[] | null>(null);
  const [profit, setProfit] = useState<Record<string, number> | null>(null);
  const [message, setMessage] = useState<Notice>({});
  const [selectedCustomer, setSelectedCustomer] = useState("");
  const [customerRisk, setCustomerRisk] = useState<Record<string, unknown> | null>(null);
  const [riskEnabled, setRiskEnabled] = useState(true);
  const [riskConfigured, setRiskConfigured] = useState(false);
  const [dailyEnabled, setDailyEnabled] = useState(true);
  const [busy, setBusy] = useState(false);

  const refresh = () => {
    setMessage({});
    return Promise.all([
      api<TeamMember[]>(user, "/team"),
      api<Plan[]>(user, "/billing/plans"),
      api<Product[]>(user, "/products"),
      api<Customer[]>(user, "/customers"),
      api<AdSpend[]>(user, "/ad-spend"),
      api<TrendData>(user, "/reports/trends"),
      api<Record<string, string>>(user, "/billing/subscription"),
      api<Record<string, number>>(user, "/reports/net-profit"),
      api<{ sharedRiskEnabled: boolean; dailySummaryEnabled: boolean; sharedRiskConfigured: boolean }>(user, "/settings"),
      api<Shop[]>(user, "/shops"),
    ]).then(([members, availablePlans, availableProducts, availableCustomers, spend, trends, currentSubscription, netProfit, settings, shops]) => {
      setTeam(members);
      setPlans(availablePlans);
      setProducts(availableProducts);
      setCustomers(availableCustomers);
      setAdSpend(spend);
      setTrend(trends);
      setSubscription(currentSubscription);
      setProfit(netProfit);
      setRiskEnabled(settings.sharedRiskEnabled);
      setRiskConfigured(settings.sharedRiskConfigured);
      setDailyEnabled(settings.dailySummaryEnabled);
      setCurrentShop(shops.find((shop) => shop.id === getActiveShop()) || null);
    }).catch((cause: unknown) => {
      setMessage({ error: cause instanceof Error ? cause.message : "Could not load reports and settings" });
    });
  };

  useEffect(() => { void refresh(); }, [user]);
  useEffect(() => {
    api<AdminShop[]>(user, "/admin/shops").then(setAdminShops).catch((cause: unknown) => {
      setAdminShops(null);
      const status = cause instanceof Error && "status" in cause && typeof cause.status === "number"
        ? cause.status : undefined;
      if (status !== 403) {
        setMessage({ error: cause instanceof Error ? cause.message : "Could not load platform administration" });
      }
    });
  }, [user]);

  async function submit(event: FormEvent<HTMLFormElement>, path: string, successMessage: string) {
    event.preventDefault();
    setBusy(true);
    setMessage({});
    const form = event.currentTarget;
    let notice = successMessage;
    const data = new FormData(form);
    try {
      if (path === "/ad-spend") {
        await api(user, path, { method: "POST", body: JSON.stringify({
          amountPaisa: takaInputToPaisa(data.get("amount")), spentOn: data.get("spentOn"),
          platform: data.get("platform"), notes: data.get("notes"),
        }) });
      } else if (path === "/team/invites") {
        const result = await api<{ notice: string }>(user, path, { method: "POST", body: JSON.stringify({ email: data.get("email") }) });
        notice = result.notice;
      } else if (path === "/feedback") {
        await api(user, path, { method: "POST", body: JSON.stringify({ category: data.get("category"), description: data.get("description") }) });
      } else if (path === "/courier-integrations") {
        await api(user, path, { method: "POST", body: JSON.stringify({ provider: data.get("provider"), configurationJson: "{}" }) });
      } else if (path === "/orders/bulk-status") {
        const orderIds = String(data.get("orderIds")).split(/[\s,]+/).map((id) => id.trim()).filter(Boolean);
        await api(user, path, { method: "POST", body: JSON.stringify({ orderIds, status: data.get("status") }) });
      } else {
        const productId = String(data.get("productId"));
        await api(user, `/products/${productId}/variants`, { method: "POST", body: JSON.stringify({
          size: data.get("size"), color: data.get("color"), sku: data.get("variantSku"), stock: Number(data.get("variantStock")),
        }) });
      }
      form.reset();
      await refresh();
      setMessage({ message: notice });
    } catch (cause) {
      setMessage({ error: cause instanceof Error ? cause.message : "The operation failed" });
    } finally {
      setBusy(false);
    }
  }

  async function setToggle(path: string, enabled: boolean) {
    setMessage({});
    try {
      await api(user, path, { method: "PUT", body: JSON.stringify({ enabled }) });
      if (path.includes("risk-pool")) setRiskEnabled(enabled);
      else setDailyEnabled(enabled);
      setMessage({ message: "Preference saved." });
    } catch (cause) {
      setMessage({ error: cause instanceof Error ? cause.message : "Could not save preference" });
    }
  }

  async function inspectCustomer(customerId: string) {
    setSelectedCustomer(customerId);
    setCustomerRisk(null);
    if (!customerId) return;
    try {
      setCustomerRisk(await api(user, `/customers/${customerId}/shared-risk`));
    } catch (cause) {
      setMessage({ error: cause instanceof Error ? cause.message : "Could not load customer risk" });
    }
  }

  async function exportData() {
    try {
      const data = await api<Record<string, unknown>>(user, "/data/export");
      download("orderbhai-data-export.json", JSON.stringify(data, null, 2), "application/json");
    } catch (cause) {
      setMessage({ error: cause instanceof Error ? cause.message : "Could not export shop data" });
    }
  }

  async function exportOrders() {
    try {
      const csv = await api<string>(user, "/orders/export.csv");
      download("orderbhai-orders.csv", csv, "text/csv");
    } catch (cause) {
      setMessage({ error: cause instanceof Error ? cause.message : "Could not export orders" });
    }
  }

  async function updatePlan(event: FormEvent<HTMLFormElement>, shop: AdminShop) {
      event.preventDefault();
      if (!window.confirm(`Confirm plan activation for ${shop.name}? Verify payment before proceeding.`)) return;
      const data = new FormData(event.currentTarget);
      try {
        await api(user, `/admin/shops/${shop.id}/activate-plan`, {
          method: "POST", body: JSON.stringify({
            planCode: data.get("planCode"), months: Number(data.get("months")), paymentReference: data.get("paymentReference"),
          }),
        });
        setMessage({ message: `Plan activation recorded for ${shop.name}.` });
        setAdminShops(await api<AdminShop[]>(user, "/admin/shops"));
      } catch (cause) { setMessage({ error: cause instanceof Error ? cause.message : "Could not activate plan" }); }
  }

  async function setSuspended(shop: AdminShop, suspended: boolean) {
      try {
        await api(user, `/admin/shops/${shop.id}/suspend`, {
          method: "POST", body: JSON.stringify({ suspended }),
        });
        setAdminShops(await api<AdminShop[]>(user, "/admin/shops"));
      } catch (cause) { setMessage({ error: cause instanceof Error ? cause.message : "Could not update shop status" }); }
  }

  async function deleteShopData() {
    if (!activeShop) return;
    if (!window.confirm(`Permanently delete all data for "${activeShop.name}"? This cannot be undone.`)) return;
    const confirmation = window.prompt(`Type the shop name exactly to confirm deletion: ${activeShop.name}`);
    if (confirmation === null) return;
    try {
      await api(user, `/data/account?confirmShopName=${encodeURIComponent(confirmation)}`, { method: "DELETE" });
      setActiveShop("");
      window.location.reload();
    } catch (cause) { setMessage({ error: cause instanceof Error ? cause.message : "Could not delete shop data" }); }
  }

  return <section className="page">
    <div className="page-heading"><div><p className="eyebrow">OPERATIONS</p><h1>Reports & settings</h1></div></div>
    {message.error && <p className="error" role="alert">{message.error}</p>}
    {message.message && <p className="success" role="status">{message.message}</p>}
    <section className="card">
      <h2>Profit after advertising</h2>
      {profit && <p>Order profit: {formatPaisa(profit.orderProfitPaisa)} ৳ · Ad spend: {formatPaisa(profit.adSpendPaisa)} ৳ · Net: <strong>{formatPaisa(profit.netProfitPaisa)} ৳</strong></p>}
      <form className="product-form" onSubmit={(event) => void submit(event, "/ad-spend", "Ad spend recorded.")}>
        <label>Amount (৳)<input name="amount" type="number" min="0" step="0.01" required /></label>
        <label>Date<input name="spentOn" type="date" required defaultValue={new Date().toISOString().slice(0, 10)} /></label>
        <label>Platform<input name="platform" required maxLength={80} placeholder="Meta, TikTok…" /></label>
        <label>Notes<input name="notes" maxLength={1000} /></label>
        <button className="primary" disabled={busy}>Record ad spend</button>
      </form>
      <div className="table-scroll"><table><thead><tr><th>Date</th><th>Platform</th><th>Amount (৳)</th><th>Notes</th></tr></thead>
        <tbody>{adSpend.map((entry) => <tr key={entry.id}><td>{entry.spent_on}</td><td>{entry.platform}</td><td>{formatPaisa(entry.amount_paisa)}</td><td>{entry.notes || "—"}</td></tr>)}</tbody></table></div>
    </section>

    <section className="card">
      <h2>Product and order trends</h2>
      <div className="table-scroll"><table><thead><tr><th>Top products</th><th>Units</th><th>Revenue (৳)</th></tr></thead>
        <tbody>{trend?.topProducts.map((item) => <tr key={item.product_name}><td>{item.product_name}</td><td>{item.units}</td><td>{formatPaisa(item.revenue_paisa)}</td></tr>)}</tbody></table></div>
      <h3>Repeat customers</h3>
      <ul>{trend?.repeatCustomers.map((customer) => <li key={customer.phone}>{customer.name} · {customer.orders} orders</li>)}</ul>
      <h3>Returns by month</h3>
      <div className="table-scroll"><table><thead><tr><th>Month</th><th>Returned</th><th>Delivered or returned</th><th>Return rate</th></tr></thead>
        <tbody>{trend?.returnsByMonth.map((month) => <tr key={month.month_start}>
          <td>{new Date(month.month_start).toLocaleDateString(undefined, { year: "numeric", month: "short" })}</td>
          <td>{month.returned}</td><td>{month.completed}</td>
          <td>{month.completed ? `${Math.round(month.returned / month.completed * 100)}%` : "—"}</td>
        </tr>)}</tbody></table></div>
    </section>

    <section className="card">
      <h2>Product variants</h2>
      <form className="product-form" onSubmit={(event) => void submit(event, "/products/variants", "Variant added.")}>
        <label>Product<select name="productId" required defaultValue=""><option value="" disabled>Select product</option>
          {products.map((product) => <option key={product.id} value={product.id}>{product.name}</option>)}</select></label>
        <label>Size<input name="size" maxLength={60} /></label><label>Color<input name="color" maxLength={60} /></label>
        <label>SKU<input name="variantSku" maxLength={80} /></label>
        <label>Stock<input name="variantStock" type="number" min="0" required /></label>
        <button className="primary" disabled={busy}>Add variant</button>
      </form>
    </section>

    <section className="card">
      <h2>Bulk order updates & exports</h2>
      <button className="quiet" onClick={() => void exportOrders()}>Download orders CSV</button>
      <form className="product-form" onSubmit={(event) => void submit(event, "/orders/bulk-status", "Selected orders updated.")}>
        <label className="full-field">Order IDs (comma or newline separated)<textarea name="orderIds" required rows={3} /></label>
        <label>Status<select name="status" defaultValue="CONFIRMED"><option>PENDING</option><option>CONFIRMED</option><option>SHIPPED</option><option>DELIVERED</option><option>RETURNED</option><option>CANCELLED</option></select></label>
        <button className="primary" disabled={busy}>Update orders</button>
      </form>
    </section>

    <section className="card">
      <h2>Team</h2>
      {!localMode && <form className="product-form" onSubmit={(event) => void submit(event, "/team/invites", "Invitation created.")}>
        <label>Staff email<input name="email" type="email" required /></label>
        <button className="primary" disabled={busy}>Invite staff</button>
      </form>}
      <ul>{team.map((member) => <li key={member.id}>{member.display_name || member.email} · {member.email} · {member.role}</li>)}</ul>
      {localMode && <p>Team invitations are available after Firebase authentication is configured.</p>}
    </section>

    <section className="card">
      <h2>Subscription</h2>
      <p>{subscription.planCode || "FREE"} · {subscription.status || "ACTIVE"}</p>
      <ul>{plans.map((plan) => <li key={plan.code}>{plan.name} · {formatPaisa(plan.monthly_price_paisa)} ৳/month · {plan.monthly_order_limit ?? "Unlimited"} monthly orders · {plan.seat_limit ?? "Unlimited"} seats</li>)}</ul>
      <p>Plan pricing and payment-provider checkout require configuration. An administrator can activate plans after payment verification.</p>
    </section>

    <section className="card">
      <h2>Preferences</h2>
      <label className="toggle"><input type="checkbox" checked={riskEnabled} onChange={(event) => void setToggle("/settings/risk-pool", event.target.checked)} /> Share hashed delivery outcomes to help flag risky orders</label>
      {!riskConfigured && <p>Cross-shop matching is currently off. Set a unique SHARED_RISK_SALT to enable it.</p>}
      <label className="toggle"><input type="checkbox" checked={dailyEnabled} onChange={(event) => void setToggle("/settings/daily-summary", event.target.checked)} /> Daily email summary (requires Brevo configuration)</label>
      <label>Customer risk profile<select value={selectedCustomer} onChange={(event) => void inspectCustomer(event.target.value)}>
        <option value="">Choose customer</option>{customers.map((customer) => <option key={customer.id} value={customer.id}>{customer.name} · {customer.phone}</option>)}
      </select></label>
      {customerRisk && <pre>{JSON.stringify(customerRisk, null, 2)}</pre>}
      {selectedCustomer && <button className="quiet" onClick={async () => {
        try {
          const optedOut = customerRisk?.optedOut === true;
          await api(user, `/customers/${selectedCustomer}/shared-risk-opt-out`, { method: "PATCH", body: JSON.stringify({ enabled: !optedOut }) });
          await inspectCustomer(selectedCustomer);
        } catch (cause) { setMessage({ error: cause instanceof Error ? cause.message : "Could not apply opt-out" }); }
      }}>{customerRisk?.optedOut === true ? "Allow customer in shared risk pool" : "Opt customer out of shared risk pool"}</button>}
    </section>

    <section className="card">
      <h2>Feedback & data</h2>
      <form className="product-form" onSubmit={(event) => void submit(event, "/feedback", "Thank you for your feedback.")}>
        <label>Category<input name="category" required maxLength={80} /></label>
        <label className="full-field">Description<textarea name="description" required maxLength={5000} rows={3} /></label>
        <button className="primary" disabled={busy}>Send feedback</button>
      </form>
      <button className="quiet" onClick={() => void exportData()}>Download shop data export</button>
      <button className="quiet" onClick={() => void api(user, "/audit").then((rows) => download("orderbhai-audit.json", JSON.stringify(rows, null, 2), "application/json")).catch((cause: unknown) => setMessage({ error: cause instanceof Error ? cause.message : "Could not export audit log" }))}>Download audit log</button>
      <p>Terms and privacy documents are drafts; legal review is required before launch.</p>
      <button className="danger" onClick={() => void deleteShopData()}>Permanently delete this shop and its data</button>
    </section>

    <section className="card">
      <h2>Courier provider</h2>
      <form className="product-form" onSubmit={(event) => void submit(event, "/courier-integrations", "Courier provider saved for later configuration.")}>
        <label>Provider<input name="provider" required maxLength={80} placeholder="Provider name" /></label>
        <button className="primary" disabled={busy}>Save courier provider</button>
      </form>
      <p>Credentials and live shipment tracking are not activated until a provider integration is configured.</p>
    </section>

    {adminShops && <section className="card">
      <h2>Platform administration</h2>
      <div className="table-scroll"><table><thead><tr><th>Shop</th><th>Plan</th><th>Orders</th><th>Actions</th></tr></thead>
        <tbody>{adminShops.map((shop) => <tr key={shop.id}><td>{shop.name}{shop.suspended ? " (suspended)" : ""}</td>
          <td>{shop.plan} · {shop.subscription_status}</td><td>{shop.order_count}</td>
          <td><form className="form-row" onSubmit={(event) => void updatePlan(event, shop)}>
            <select name="planCode" defaultValue="GROWTH">{plans.map((plan) => <option key={plan.code} value={plan.code}>{plan.name}</option>)}</select>
            <input name="months" type="number" min="1" max="36" defaultValue="1" aria-label="Subscription months" />
            <input name="paymentReference" maxLength={200} placeholder="Payment reference" aria-label="Payment reference" />
            <button className="small-button">Activate after verification</button>
          </form>
          <button className="small-button" onClick={() => void setSuspended(shop, !shop.suspended)}>
            {shop.suspended ? "Restore shop" : "Suspend shop"}
          </button></td></tr>)}</tbody></table></div>
    </section>}
  </section>;
}

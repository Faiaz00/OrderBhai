import { useEffect, useMemo, useRef, useState, type FormEvent } from "react";
import {
  createUserWithEmailAndPassword,
  onAuthStateChanged,
  sendEmailVerification,
  sendPasswordResetEmail,
  signInWithEmailAndPassword,
  signOut,
  type User,
} from "firebase/auth";
import {
  api, clearLocalAuthToken, getActiveShop, getLocalAuthToken, localMode, setActiveShop,
  setLocalAuthToken, type Customer, type Order, type Product, type Shop,
} from "./lib/api";
import { formatPaisa, paisaToTakaInput, takaInputToPaisa } from "./lib/money";
import { auth, firebaseConfigured } from "./lib/firebase";
import { Operations } from "./Operations";

type Page = "dashboard" | "orders" | "products" | "customers" | "operations";
type Plan = { plan: string; planName: string; monthlyOrderLimit: number; ordersUsed: number; ordersRemaining: number; warningThreshold: number };
type Summary = {
  today: { orders: number; revenue_paisa: number; profit_paisa: number };
  month: { orders: number; revenue_paisa: number; profit_paisa: number };
  statusCounts: Record<string, number>;
};
type ParsedChat = {
  customer: { name: string | null; phone: string | null; address: string | null };
  items: { name: string; quantity: number; unitPricePaisa: number; productId: string | null; matched: boolean }[];
  deliveryChargePaisa: number; deliveryCostPaisa?: number; discountPaisa: number; requiresReview: boolean;
};
type Variant = { id: string; product_id: string; size: string | null; color: string | null; sku: string | null; stock: number };

const labels = {
  en: {
    dashboard: "Dashboard", orders: "Orders", products: "Products", customers: "Customers",
    operations: "Reports & settings",
    newOrder: "New order", logout: "Sign out", login: "Sign in", signup: "Create account",
    shopName: "Shop name", createShop: "Create shop", name: "Name", phone: "Phone",
    address: "Address", save: "Save", cancel: "Cancel", stock: "Stock", price: "Selling price (৳)",
    cost: "Cost price (৳)", sku: "SKU", lowStock: "Low-stock threshold", addProduct: "Add product",
    addCustomer: "Add customer", search: "Search", status: "Status", parseChat: "Parse chat",
    chatHint: "Paste customer chat here; review all fields before saving.", totalOrders: "Orders this month",
    revenue: "Revenue", profit: "Profit", today: "Today", thisMonth: "This month", print: "Print A6 slip",
    confirm: "Confirm", ship: "Ship", deliver: "Mark delivered", return: "Mark returned",
    noShop: "Create your shop workspace to continue.", setup: "Configure Firebase and API environment variables to use the app.",
    choose: "Select a shop", saving: "Saving…",
  },
  bn: {
    dashboard: "ড্যাশবোর্ড", orders: "অর্ডার", products: "পণ্য", customers: "ক্রেতা",
    operations: "রিপোর্ট ও সেটিংস",
    newOrder: "নতুন অর্ডার", logout: "সাইন আউট", login: "লগ ইন", signup: "অ্যাকাউন্ট তৈরি",
    shopName: "দোকানের নাম", createShop: "দোকান তৈরি", name: "নাম", phone: "ফোন",
    address: "ঠিকানা", save: "সংরক্ষণ", cancel: "বাতিল", stock: "স্টক", price: "বিক্রয় মূল্য (৳)",
    cost: "ক্রয় মূল্য (৳)", sku: "SKU", lowStock: "কম স্টকের সীমা", addProduct: "পণ্য যোগ করুন",
    addCustomer: "ক্রেতা যোগ করুন", search: "খুঁজুন", status: "অবস্থা", parseChat: "চ্যাট বিশ্লেষণ",
    chatHint: "ক্রেতার মেসেজ দিন; সংরক্ষণের আগে সব তথ্য যাচাই করুন।", totalOrders: "এই মাসের অর্ডার",
    revenue: "বিক্রয়", profit: "লাভ", today: "আজ", thisMonth: "এই মাস", print: "A6 স্লিপ প্রিন্ট",
    confirm: "নিশ্চিত", ship: "পাঠান", deliver: "ডেলিভারি হয়েছে", return: "ফেরত",
    noShop: "চালিয়ে যেতে আপনার দোকান তৈরি করুন।", setup: "অ্যাপ ব্যবহারে Firebase ও API environment variables কনফিগার করুন।",
    choose: "দোকান নির্বাচন", saving: "সংরক্ষণ হচ্ছে…",
  },
};

function ErrorMessage({ message }: { message: string }) {
  return message ? <p className="error" role="alert">{message}</p> : null;
}

export default function App() {
  const [user, setUser] = useState<User | null>(null);
  const [localAuthenticated, setLocalAuthenticated] = useState(() => Boolean(getLocalAuthToken()));
  const [loading, setLoading] = useState(true);
  const [shopsLoaded, setShopsLoaded] = useState(false);
  const [shopLoadFailed, setShopLoadFailed] = useState(false);
  const [lang, setLang] = useState<"en" | "bn">("en");
  const [error, setError] = useState("");
  const [shops, setShops] = useState<Shop[]>([]);
  const [shopId, setShopId] = useState(getActiveShop());
  const [page, setPage] = useState<Page>("dashboard");
  const t = labels[lang];

  useEffect(() => {
    if (localMode) {
      setLoading(false);
      if (!getLocalAuthToken()) {
        setShopsLoaded(true);
        return;
      }
      setShopLoadFailed(false);
      api<Shop[]>(null, "/shops").then((available) => {
        setShops(available);
        const stored = getActiveShop();
        const chosen = available.some((shop) => shop.id === stored) ? stored : (available[0]?.id || "");
        setShopId(chosen);
        setActiveShop(chosen);
        setShopLoadFailed(false);
        setShopsLoaded(true);
      }).catch((cause: unknown) => {
        const status = cause instanceof Error && "status" in cause && typeof cause.status === "number"
          ? cause.status : undefined;
        if (status === 401) {
          clearLocalAuthToken();
          setLocalAuthenticated(false);
        } else {
          setError(cause instanceof Error ? cause.message : "Could not load your local shops");
          setShopLoadFailed(true);
        }
        setShopsLoaded(true);
      });
      return;
    }
    if (!auth) { setLoading(false); return; }
    return onAuthStateChanged(auth, async (currentUser) => {
      setUser(currentUser);
      setLoading(false);
      setError("");
      if (currentUser) {
        setShopsLoaded(false);
        setShopLoadFailed(false);
        try {
          await api(currentUser, "/auth/session", { method: "POST" });
          const inviteToken = new URLSearchParams(window.location.search).get("invite");
          if (inviteToken) {
            try {
              await api(currentUser, `/team/invites/accept?token=${encodeURIComponent(inviteToken)}`, { method: "POST" });
            } catch (cause) {
              setError(cause instanceof Error ? cause.message : "Could not accept team invitation");
            } finally {
              window.history.replaceState({}, "", window.location.pathname);
            }
          }
          const available = await api<Shop[]>(currentUser, "/shops");
          setShops(available);
          const stored = getActiveShop();
          const chosen = available.some((shop) => shop.id === stored) ? stored : (available[0]?.id || "");
          setShopId(chosen);
          setActiveShop(chosen);
          setShopLoadFailed(false);
        } catch (cause) {
          setError(cause instanceof Error ? cause.message : "Could not load your shops");
          setShopLoadFailed(true);
        } finally {
          setShopsLoaded(true);
        }
      } else {
        setShops([]);
        setShopId("");
        setActiveShop("");
        setShopLoadFailed(false);
        setShopsLoaded(true);
      }
    });
  }, []);

  if (loading) return <main className="center"><p>Loading OrderBhai…</p></main>;
  if (!localMode && (!firebaseConfigured || !auth)) return <main className="center"><section className="card setup"><Brand /><h1>OrderBhai</h1><p>{t.setup}</p><code>VITE_FIREBASE_API_KEY · VITE_FIREBASE_AUTH_DOMAIN · VITE_FIREBASE_PROJECT_ID · VITE_FIREBASE_APP_ID · VITE_API_BASE_URL</code></section></main>;
  if (localMode && !localAuthenticated) return <Login onSignedIn={() => {
    setLocalAuthenticated(true);
    setShopsLoaded(false);
    setShopLoadFailed(false);
    api<Shop[]>(null, "/shops").then((available) => {
      setShops(available);
      const stored = getActiveShop();
      const chosen = available.some((shop) => shop.id === stored) ? stored : (available[0]?.id || "");
      setShopId(chosen);
      setActiveShop(chosen);
      setShopLoadFailed(false);
      setShopsLoaded(true);
    }).catch((cause: unknown) => {
      setError(cause instanceof Error ? cause.message : "Could not load your local shops");
      setShopLoadFailed(true);
      setShopsLoaded(true);
    });
  }} lang={lang} setLang={setLang} />;
  if (!user && !localMode) return <Login onSignedIn={(signedIn) => { setShopsLoaded(false); setUser(signedIn); }} lang={lang} setLang={setLang} />;
  if (!shopsLoaded) return <main className="center"><p>Loading your workspace…</p></main>;

  const selectShop = (id: string) => { setShopId(id); setActiveShop(id); };
  const logOut = () => {
    if (localMode) {
      clearLocalAuthToken();
      setLocalAuthenticated(false);
      setShops([]);
      setShopId("");
      setActiveShop("");
      setShopsLoaded(true);
    } else if (auth) {
      void signOut(auth);
    }
  };
  return (
    <div className="app-shell">
      <aside className="sidebar">
        <Brand />
        <div className="shop-picker">
          <label htmlFor="shop-select">{t.choose}</label>
          <select id="shop-select" value={shopId} onChange={(event) => selectShop(event.target.value)}>
            <option value="">—</option>
            {shops.map((shop) => <option key={shop.id} value={shop.id}>{shop.name}</option>)}
          </select>
        </div>
        <nav aria-label="Main navigation">
          {(["dashboard", "orders", "products", "customers", "operations"] as Page[]).map((item) =>
            <button className={page === item ? "nav-item active" : "nav-item"} key={item} onClick={() => setPage(item)}>{t[item]}</button>)}
        </nav>
        <div className="sidebar-bottom">
          <button className="nav-item" onClick={() => setLang(lang === "en" ? "bn" : "en")}>{lang === "en" ? "বাংলা" : "English"}</button>
          <button className="nav-item" onClick={logOut}>{t.logout}</button>
        </div>
      </aside>
      <main className="content">
        <header className="mobile-header"><Brand />
          {shops.length > 0 && <select aria-label={t.choose} value={shopId} onChange={(event) => selectShop(event.target.value)}>
            {shops.map((shop) => <option key={shop.id} value={shop.id}>{shop.name}</option>)}
          </select>}
          <button className="quiet" onClick={() => setLang(lang === "en" ? "bn" : "en")}>{lang === "en" ? "বাংলা" : "English"}</button>
          <button className="quiet" onClick={logOut}>{t.logout}</button></header>
        <ErrorMessage message={error} />
        {shopLoadFailed
          ? <section className="page narrow"><h1>Could not load your shops</h1><p>Check your connection and try again.</p><button className="primary" onClick={() => window.location.reload()}>Retry</button></section>
          : !shops.length || !shopId
          ? <Onboarding user={user} onCreated={(shop) => { setShops([shop]); selectShop(shop.id); }} t={t} />
          : page === "dashboard" ? <Dashboard key={shopId} user={user} t={t} onNewOrder={() => setPage("orders")} />
          : page === "products" ? <Products key={shopId} user={user} t={t} />
          : page === "customers" ? <Customers key={shopId} user={user} t={t} />
          : page === "operations" ? <Operations key={shopId} user={user} />
          : <Orders key={shopId} user={user} products={[]} t={t} />}
      </main>
    </div>
  );
}

function Brand() {
  return <div className="brand"><span className="brand-mark">O</span><span>OrderBhai</span></div>;
}

function Login({ onSignedIn, lang, setLang }: {
  onSignedIn: (user: User | null) => void; lang: "en" | "bn"; setLang: (lang: "en" | "bn") => void;
}) {
  const [signup, setSignup] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const [notice, setNotice] = useState("");
  const emailInput = useRef<HTMLInputElement>(null);
  const t = labels[lang];
  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setBusy(true); setError(""); setNotice("");
    const data = new FormData(event.currentTarget);
    try {
      const email = String(data.get("email"));
      const password = String(data.get("password"));
      if (localMode) {
        const result = await api<{ token: string }>(null, signup ? "/auth/local/register" : "/auth/local/login", {
          method: "POST",
          body: JSON.stringify({
            email,
            password,
            ...(signup ? { name: String(data.get("name")) } : {}),
          }),
        });
        setLocalAuthToken(result.token);
        onSignedIn(null);
        return;
      }
      const result = signup
        ? await createUserWithEmailAndPassword(auth!, email, password)
        : await signInWithEmailAndPassword(auth!, email, password);
      if (signup) {
        await sendEmailVerification(result.user);
        await signOut(auth!);
        setNotice("Verification email sent. Verify your address, then sign in.");
        return;
      }
      if (!result.user.emailVerified) {
        await sendEmailVerification(result.user);
        await signOut(auth!);
        setNotice("Verify your email before signing in. A new verification email was sent.");
        return;
      }
      onSignedIn(result.user);
    } catch (cause) {
      const status = cause instanceof Error && "status" in cause && typeof cause.status === "number"
        ? cause.status : undefined;
      setError(localMode && status === 404
        ? "Local sign-in is unavailable. Restart the API with the local profile, then try again."
        : cause instanceof Error ? cause.message : "Authentication failed");
    } finally { setBusy(false); }
  }
  async function resetPassword() {
    setError(""); setNotice("");
    const email = emailInput.current?.value.trim() || "";
    if (!email) { setError("Enter your email address first."); return; }
    try {
      await sendPasswordResetEmail(auth!, email);
      setNotice("Password reset email sent. Check your inbox.");
    } catch (cause) {
      setError(cause instanceof Error ? cause.message : "Could not send password reset email");
    }
  }
  return <main className="center"><section className="card login-card"><Brand /><h1>{signup ? t.signup : t.login}</h1>
    {localMode && <p className="muted">Your account is stored in your local PostgreSQL database.</p>}
    <form onSubmit={submit} className="form-stack">
      {localMode && signup && <label>{t.name}<input name="name" autoComplete="name" required /></label>}
      <label>Email<input ref={emailInput} name="email" type="email" autoComplete="email" required /></label>
      <label>Password<input name="password" type="password" autoComplete={signup ? "new-password" : "current-password"} minLength={localMode ? 8 : 6} required /></label>
      <ErrorMessage message={error} />
      {notice && <p className="success" role="status">{notice}</p>}
      <button className="primary" disabled={busy}>{busy ? t.saving : signup ? t.signup : t.login}</button>
    </form>
    {!localMode && !signup && <button className="text-button" onClick={() => void resetPassword()}>Forgot password?</button>}
    <button className="text-button" onClick={() => setSignup(!signup)}>{signup ? "Already have an account? Sign in" : "New here? Create an account"}</button>
    <button className="text-button" onClick={() => setLang(lang === "en" ? "bn" : "en")}>{lang === "en" ? "বাংলা" : "English"}</button>
  </section></main>;
}

function Onboarding({ user, onCreated, t }: { user: User | null; onCreated: (shop: Shop) => void; t: typeof labels.en }) {
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault(); setBusy(true); setError("");
    const name = new FormData(event.currentTarget).get("name");
    try { onCreated(await api<Shop>(user, "/shops", { method: "POST", body: JSON.stringify({ name }) })); }
    catch (cause) { setError(cause instanceof Error ? cause.message : "Could not create shop"); }
    finally { setBusy(false); }
  }
  return <section className="page narrow"><p className="eyebrow">WORKSPACE SETUP</p><h1>{t.noShop}</h1>
    <form className="card form-stack" onSubmit={submit}><label>{t.shopName}<input name="name" required maxLength={160} /></label>
      <ErrorMessage message={error} /><button className="primary" disabled={busy}>{busy ? t.saving : t.createShop}</button></form>
  </section>;
}

function Dashboard({ user, t, onNewOrder }: { user: User | null; t: typeof labels.en; onNewOrder: () => void }) {
  const [summary, setSummary] = useState<Summary | null>(null);
  const [plan, setPlan] = useState<Plan | null>(null);
  const [error, setError] = useState("");
  useEffect(() => {
    Promise.all([api<Summary>(user, "/reports/summary"), api<Plan>(user, "/billing/plan")])
      .then(([report, usage]) => { setSummary(report); setPlan(usage); })
      .catch((cause: unknown) => setError(cause instanceof Error ? cause.message : "Could not load dashboard"));
  }, [user]);
  return <section className="page">
    <div className="page-heading"><div><p className="eyebrow">{t.dashboard}</p><h1>{t.dashboard}</h1></div><button className="primary" onClick={onNewOrder}>＋ {t.newOrder}</button></div>
    <ErrorMessage message={error} />
    {plan && <div className="usage card"><div><strong>{t.totalOrders}</strong><span>{plan.ordersUsed} / {plan.monthlyOrderLimit < 0 ? "∞" : plan.monthlyOrderLimit}</span></div>
      {plan.monthlyOrderLimit >= 0 && <div className="progress"><i style={{ width: `${Math.min(100, plan.ordersUsed / Math.max(1, plan.monthlyOrderLimit) * 100)}%` }} /></div>}
      <small className={plan.ordersUsed >= plan.warningThreshold ? "usage-warning" : ""}>
        {plan.monthlyOrderLimit < 0 ? `Unlimited orders on ${plan.planName}` : `${plan.ordersRemaining} orders remaining on ${plan.planName}`}
        {plan.monthlyOrderLimit >= 0 && plan.ordersUsed >= plan.warningThreshold && plan.ordersRemaining > 0 ? " · Approaching monthly limit" : ""}
      </small></div>}
    <h2>{t.today}</h2><MetricCards data={summary?.today} t={t} />
    <h2>{t.thisMonth}</h2><MetricCards data={summary?.month} t={t} />
    <div className="card"><h2>{t.status}</h2><div className="status-counts">{Object.entries(summary?.statusCounts || {}).map(([status, count]) =>
      <span key={status} className="status-pill">{status} <b>{count}</b></span>)}</div></div>
  </section>;
}

function MetricCards({ data, t }: { data?: Summary["today"]; t: typeof labels.en }) {
  return <div className="metrics">
    <article className="card metric"><span>{t.orders}</span><strong>{data?.orders ?? "—"}</strong></article>
    <article className="card metric"><span>{t.revenue}</span><strong>{data ? formatPaisa(data.revenue_paisa) : "—"} <small>৳</small></strong></article>
    <article className="card metric"><span>{t.profit}</span><strong>{data ? formatPaisa(data.profit_paisa) : "—"} <small>৳</small></strong></article>
  </div>;
}

function Products({ user, t }: { user: User | null; t: typeof labels.en }) {
  const [products, setProducts] = useState<Product[]>([]);
  const [editing, setEditing] = useState<Product | null>(null);
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  const refresh = () => api<Product[]>(user, "/products").then(setProducts).catch((cause: unknown) =>
    setError(cause instanceof Error ? cause.message : "Could not load products"));
  useEffect(() => { void refresh(); }, [user]);
  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault(); setBusy(true); setError("");
    const form = event.currentTarget;
    const data = new FormData(form);
    const number = (key: string) => takaInputToPaisa(data.get(key));
    try {
      let photoUrl: string | null = String(data.get("photoUrl") || "") || null;
      const photo = data.get("photo");
      if (photo instanceof File && photo.size > 0) {
        const signature = await api<{
          uploadUrl: string; apiKey: string; timestamp: number; folder: string;
          uploadPreset: string; signature: string;
        }>(user, "/products/upload-signature", {
          method: "POST",
          body: JSON.stringify({ contentType: photo.type, sizeBytes: photo.size }),
        });
        const upload = new FormData();
        upload.set("file", photo);
        upload.set("api_key", signature.apiKey);
        upload.set("timestamp", String(signature.timestamp));
        upload.set("folder", signature.folder);
        upload.set("upload_preset", signature.uploadPreset);
        upload.set("signature", signature.signature);
        const response = await fetch(signature.uploadUrl, { method: "POST", body: upload });
        const uploaded = await response.json() as { secure_url?: string; error?: { message?: string } };
        if (!response.ok || !uploaded.secure_url) {
          throw new Error(uploaded.error?.message || "Photo upload failed");
        }
        photoUrl = uploaded.secure_url;
      }
      await api(user, editing ? `/products/${editing.id}` : "/products", { method: editing ? "PUT" : "POST", body: JSON.stringify({
        name: data.get("name"), sku: data.get("sku"), sellingPricePaisa: number("price"),
        costPricePaisa: number("cost"), stock: number("stock"), lowStockThreshold: number("threshold"),
        photoUrl,
      }) });
      form.reset(); setEditing(null); await refresh();
    } catch (cause) { setError(cause instanceof Error ? cause.message : "Could not save product"); }
    finally { setBusy(false); }
  }
  return <section className="page"><div className="page-heading"><div><p className="eyebrow">{t.products}</p><h1>{t.products}</h1></div></div>
    <ErrorMessage message={error} />
    <form className="card product-form" onSubmit={submit}><h2>{editing ? "Edit product" : t.addProduct}</h2>
      <label>{t.name}<input key={`name-${editing?.id || "new"}`} name="name" defaultValue={editing?.name || ""} required /></label>
      <label>{t.sku}<input key={`sku-${editing?.id || "new"}`} name="sku" defaultValue={editing?.sku || ""} /></label>
      <label>{t.price}<input key={`price-${editing?.id || "new"}`} name="price" type="number" min="0" step="0.01" defaultValue={editing ? paisaToTakaInput(editing.selling_price_paisa) : ""} required /></label>
      <label>{t.cost}<input key={`cost-${editing?.id || "new"}`} name="cost" type="number" min="0" step="0.01" defaultValue={editing ? paisaToTakaInput(editing.cost_price_paisa) : ""} required /></label>
      <label>{t.stock}<input key={`stock-${editing?.id || "new"}`} name="stock" type="number" min="0" defaultValue={editing?.stock ?? ""} required /></label>
      <label>{t.lowStock}<input key={`threshold-${editing?.id || "new"}`} name="threshold" type="number" min="0" defaultValue={editing?.low_stock_threshold ?? 0} required /></label>
      <label className="full-field">Product photo<input name="photo" type="file" accept="image/jpeg,image/png,image/webp" /></label>
      <label className="full-field">Or photo URL<input key={`photo-${editing?.id || "new"}`} name="photoUrl" type="url" defaultValue={editing?.photo_url || ""} /></label>
      <div className="form-actions full-field">
        {editing && <button type="button" className="quiet" onClick={() => setEditing(null)}>{t.cancel}</button>}
        <button className="primary" disabled={busy}>{busy ? t.saving : editing ? "Update product" : t.addProduct}</button>
      </div>
    </form>
    <div className="card table-card"><div className="table-scroll"><table><thead><tr><th>{t.name}</th><th>{t.sku}</th><th>{t.price}</th><th>{t.stock}</th><th>Actions</th></tr></thead>
      <tbody>{products.map((product) => <tr key={product.id}><td>{product.name}</td><td>{product.sku || "—"}</td>
        <td>{formatPaisa(product.selling_price_paisa)} ৳</td><td>{product.stock}{product.stock <= product.low_stock_threshold && <span className="low-stock">Low</span>}</td>
        <td><button className="small-button" onClick={() => setEditing(product)}>Edit</button>
          <button className="small-button" onClick={() => {
            if (!window.confirm(`Delete ${product.name}?`)) return;
            void api(user, `/products/${product.id}`, { method: "DELETE" }).then(refresh)
              .catch((cause: unknown) => setError(cause instanceof Error ? cause.message : "Could not delete product"));
          }}>Delete</button></td></tr>)}
      {!products.length && <tr><td colSpan={5} className="empty">No products yet</td></tr>}</tbody></table></div></div>
  </section>;
}

function Customers({ user, t }: { user: User | null; t: typeof labels.en }) {
  const [customers, setCustomers] = useState<Customer[]>([]);
  const [search, setSearch] = useState("");
  const [selectedCustomerId, setSelectedCustomerId] = useState("");
  const [customerNotes, setCustomerNotes] = useState("");
  const [customerBlocked, setCustomerBlocked] = useState(false);
  const [error, setError] = useState("");
  const refresh = () => api<Customer[]>(user, `/customers${search ? `?search=${encodeURIComponent(search)}` : ""}`)
    .then(setCustomers).catch((cause: unknown) => setError(cause instanceof Error ? cause.message : "Could not load customers"));
  useEffect(() => { void refresh(); }, [user, search]);
  useEffect(() => {
    if (!selectedCustomerId) return;
    api<{ notes: string; blocked: boolean }>(user, `/customers/${selectedCustomerId}/notes`)
      .then((record) => { setCustomerNotes(record.notes); setCustomerBlocked(record.blocked); })
      .catch((cause: unknown) => setError(cause instanceof Error ? cause.message : "Could not load customer details"));
  }, [user, selectedCustomerId]);
  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault(); setError("");
    const form = event.currentTarget;
    const data = new FormData(form);
    try {
      await api(user, "/customers", { method: "POST", body: JSON.stringify({
        name: data.get("name"), phone: data.get("phone"), address: data.get("address"),
      }) });
      form.reset(); await refresh();
    } catch (cause) { setError(cause instanceof Error ? cause.message : "Could not save customer"); }
  }
  async function saveCustomerNotes(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    try {
      await api(user, `/customers/${selectedCustomerId}/notes`, {
        method: "PUT", body: JSON.stringify({ notes: customerNotes }),
      });
    } catch (cause) { setError(cause instanceof Error ? cause.message : "Could not save customer notes"); }
  }
  async function updateBlock(blocked: boolean) {
    try {
      await api(user, `/customers/${selectedCustomerId}/block`, {
        method: "PATCH", body: JSON.stringify({ blocked }),
      });
      setCustomerBlocked(blocked);
    } catch (cause) { setError(cause instanceof Error ? cause.message : "Could not update customer block status"); }
  }
  return <section className="page"><div className="page-heading"><div><p className="eyebrow">{t.customers}</p><h1>{t.customers}</h1></div></div>
    <ErrorMessage message={error} />
    <form className="card form-row" onSubmit={submit}><label>{t.name}<input name="name" required /></label>
      <label>{t.phone}<input name="phone" inputMode="tel" placeholder="01XXXXXXXXX" required /></label>
      <label>{t.address}<input name="address" /></label><button className="primary">{t.addCustomer}</button>
    </form>
    <label className="search-field">{t.search}<input value={search} onChange={(event) => setSearch(event.target.value)} /></label>
    <section className="card form-stack">
      <h2>Customer notes and blocklist</h2>
      <label>Customer<select value={selectedCustomerId} onChange={(event) => setSelectedCustomerId(event.target.value)}>
        <option value="">Select a customer</option>{customers.map((customer) =>
          <option key={customer.id} value={customer.id}>{customer.name} · {customer.phone}</option>)}
      </select></label>
      {selectedCustomerId && <>
        <form onSubmit={(event) => void saveCustomerNotes(event)} className="form-stack">
          <label>Private shop notes<textarea value={customerNotes} onChange={(event) => setCustomerNotes(event.target.value)} maxLength={10000} rows={3} /></label>
          <button className="secondary">{t.save}</button>
        </form>
        <label className="toggle"><input type="checkbox" checked={customerBlocked} onChange={(event) => void updateBlock(event.target.checked)} /> Block new orders from this customer</label>
      </>}
    </section>
    <div className="card table-card"><div className="table-scroll"><table><thead><tr><th>{t.name}</th><th>{t.phone}</th><th>{t.address}</th></tr></thead>
      <tbody>{customers.map((customer) => <tr key={customer.id}><td>{customer.name}</td><td>{customer.phone}</td><td>{customer.address || "—"}</td></tr>)}
      {!customers.length && <tr><td colSpan={3} className="empty">No customers found</td></tr>}</tbody></table></div></div>
  </section>;
}

function Orders({ user, products: _products, t }: { user: User | null; products: Product[]; t: typeof labels.en }) {
  const [orders, setOrders] = useState<Order[]>([]);
  const [products, setProducts] = useState<Product[]>([]);
  const [variants, setVariants] = useState<Variant[]>([]);
  const [variantSelections, setVariantSelections] = useState<Record<string, string>>({});
  const [search, setSearch] = useState("");
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  const [risk, setRisk] = useState<{ label: string; returnedOrders: number; completedOrders: number; returnRate: number } | null>(null);
  const [parsed, setParsed] = useState<ParsedChat | null>(null);
  const [editingOrder, setEditingOrder] = useState<Record<string, unknown> | null>(null);
  const [selectedOrder, setSelectedOrder] = useState<Record<string, unknown> | null>(null);
  const [chat, setChat] = useState("");
  const [orderStatus, setOrderStatus] = useState("");
  const [fromDate, setFromDate] = useState("");
  const [toDate, setToDate] = useState("");
  const [orderPage, setOrderPage] = useState(0);
  const filters = new URLSearchParams();
  if (search) filters.set("search", search);
  if (orderStatus) filters.set("status", orderStatus);
  if (fromDate) filters.set("from", fromDate);
  if (toDate) filters.set("to", toDate);
  filters.set("page", String(orderPage));
  const [totalOrders, setTotalOrders] = useState(0);
  const refresh = () => api<{ items: Order[]; total: number }>(user, `/orders?${filters.toString()}`)
    .then((result) => { setOrders(result.items); setTotalOrders(result.total); }).catch((cause: unknown) =>
      setError(cause instanceof Error ? cause.message : "Could not load orders"));
  useEffect(() => {
    void refresh();
  }, [user, search, orderStatus, fromDate, toDate, orderPage]);
  useEffect(() => {
    api<Product[]>(user, "/products").then(setProducts).catch((cause: unknown) =>
      setError(cause instanceof Error ? cause.message : "Could not load products"));
    api<Variant[]>(user, "/products/variants").then(setVariants).catch((cause: unknown) =>
      setError(cause instanceof Error ? cause.message : "Could not load product variants"));
  }, [user]);
  const lines = useMemo(() => parsed?.items.map((item) => ({
    productId: item.productId,
    variantId: null as string | null,
    name: item.name,
    quantity: item.quantity,
    unitPricePaisa: item.unitPricePaisa,
    costPricePaisa: products.find((product) => product.id === item.productId)?.cost_price_paisa || 0,
  })) || [], [parsed, products]);
  async function checkRisk(phone: string) {
    if (!phone) return;
    try { setRisk(await api(user, `/customers/risk?phone=${encodeURIComponent(phone)}`)); }
    catch (cause) { setRisk(null); setError(cause instanceof Error ? cause.message : "Could not check customer risk"); }
  }
  async function parse(event: FormEvent<HTMLFormElement>) {
    event.preventDefault(); setError("");
    try {
      setVariantSelections({});
      setParsed(await api<ParsedChat>(user, "/orders/parse-chat", {
        method: "POST", body: JSON.stringify({ text: chat }),
      }));
    }
    catch (cause) { setError(cause instanceof Error ? cause.message : "Parsing unavailable. Enter the order manually."); }
  }
  async function createOrder(event: FormEvent<HTMLFormElement>) {
    event.preventDefault(); setBusy(true); setError("");
    const form = event.currentTarget;
    const data = new FormData(form);
    const parsedItems = lines.length ? lines : [];
    const manualName = String(data.get("manualName") || "");
    const manualQuantity = Number(data.get("manualQuantity") || 0);
    const manualPrice = takaInputToPaisa(data.get("manualPrice"));
    const items = [...parsedItems];
    for (const item of items) {
      if (item.productId) item.variantId = variantSelections[item.productId] || null;
    }
    if (manualName && manualQuantity > 0) items.push({
      productId: null, variantId: null, name: manualName, quantity: manualQuantity,
      unitPricePaisa: manualPrice, costPricePaisa: 0,
    });
    if (!items.length) { setError("Add an item or parse the customer chat first."); setBusy(false); return; }
    try {
      await api(user, editingOrder ? `/orders/${String(editingOrder.id)}` : "/orders", {
        method: editingOrder ? "PUT" : "POST", body: JSON.stringify({
        customer: { name: data.get("customerName"), phone: data.get("customerPhone"), address: data.get("customerAddress") },
        items,
        deliveryChargePaisa: takaInputToPaisa(data.get("delivery")),
        deliveryCostPaisa: takaInputToPaisa(data.get("deliveryCost")),
        discountPaisa: takaInputToPaisa(data.get("discount")),
        paymentMethod: "CASH_ON_DELIVERY",
      }) });
      form.reset(); setParsed(null); setEditingOrder(null); setChat(""); setRisk(null); setVariantSelections({}); await refresh();
    } catch (cause) { setError(cause instanceof Error ? cause.message : "Could not create order"); }
    finally { setBusy(false); }
  }
  async function transition(order: Order, status: string) {
    setError("");
    try { await api(user, `/orders/${order.id}/status`, { method: "PATCH", body: JSON.stringify({ status }) }); await refresh(); }
    catch (cause) { setError(cause instanceof Error ? cause.message : "Could not update status"); }
  }
  async function viewOrder(order: Order, edit = false) {
    setError("");
    try {
      const detail = await api<Record<string, unknown>>(user, `/orders/${order.id}`);
      setSelectedOrder(detail);
      if (edit && order.status === "PENDING") {
        const customer = {
          name: String(detail.customer_name || ""),
          phone: String(detail.customer_phone || ""),
          address: detail.customer_address ? String(detail.customer_address) : null,
        };
        const items = (detail.items as Record<string, unknown>[]).map((item) => ({
          name: String(item.product_name), quantity: Number(item.quantity),
          unitPricePaisa: Number(item.unit_price_paisa),
          productId: item.product_id ? String(item.product_id) : null,
          matched: Boolean(item.product_id),
        }));
        setVariantSelections(Object.fromEntries((detail.items as Record<string, unknown>[])
          .filter((item) => item.product_id && item.variant_id)
          .map((item) => [String(item.product_id), String(item.variant_id)])));
        setEditingOrder(detail);
        setParsed({
          customer, items,
          deliveryChargePaisa: Number(detail.delivery_charge_paisa),
          deliveryCostPaisa: Number(detail.delivery_cost_paisa || 0),
          discountPaisa: Number(detail.discount_paisa), requiresReview: true,
        });
      }
    } catch (cause) { setError(cause instanceof Error ? cause.message : "Could not load order detail"); }
  }
  async function saveCourier(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (!selectedOrder) return;
    const data = new FormData(event.currentTarget);
    try {
      setSelectedOrder(await api<Record<string, unknown>>(user, `/orders/${String(selectedOrder.id)}/courier`, {
        method: "PATCH",
        body: JSON.stringify({ courierName: data.get("courierName"), trackingNumber: data.get("trackingNumber") }),
      }));
    } catch (cause) { setError(cause instanceof Error ? cause.message : "Could not save tracking information"); }
  }
  async function printSlip(order: Order) {
    setError("");
    try {
      const slip = await api<Record<string, unknown>>(user, `/orders/${order.id}/courier-slip`);
      const popup = window.open("", "_blank", "width=420,height=600");
      if (!popup) throw new Error("Allow pop-ups to print the courier slip");
      const escape = (value: unknown) => String(value ?? "").replace(/[&<>"']/g, (character) =>
        ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", "\"": "&quot;", "'": "&#39;" })[character] || character);
      const itemRows = ((slip.items || []) as Record<string, unknown>[]).map((item) =>
        `<li>${escape(item.product_name)} × ${escape(item.quantity)} — ${formatPaisa(Number(item.unit_price_paisa) * Number(item.quantity))} ৳</li>`).join("");
      popup.document.write(`<html><head><title>Courier slip</title><style>@page{size:A6;margin:10mm}body{font:14px Arial;padding:8px}h1{font-size:20px}hr{border:0;border-top:1px solid #aaa}</style></head><body><h1>OrderBhai courier slip</h1><p>Order: ${escape(slip.id)}</p><p>Customer: ${escape(slip.customer_name)}</p><p>Phone: ${escape(slip.customer_phone)}</p><p>Address: ${escape(slip.customer_address || "—")}</p><ul>${itemRows}</ul><hr/><p>Total: ${formatPaisa(Number(slip.subtotal_paisa) - Number(slip.discount_paisa) + Number(slip.delivery_charge_paisa))} ৳</p></body></html>`);
      popup.document.close(); popup.focus(); popup.print();
    } catch (cause) { setError(cause instanceof Error ? cause.message : "Could not load courier slip"); }
  }
  return <section className="page"><div className="page-heading"><div><p className="eyebrow">{t.orders}</p><h1>{t.orders}</h1></div></div>
    <ErrorMessage message={error} />
    <form className="card form-stack" onSubmit={parse}><h2>{t.parseChat}</h2><p className="muted">{t.chatHint}</p>
      <textarea value={chat} onChange={(event) => setChat(event.target.value)} maxLength={8000} rows={4} required />
      <button className="secondary">{t.parseChat}</button>
      <button type="button" className="text-button" onClick={() => setParsed({
        customer: { name: null, phone: null, address: null }, items: [],
        deliveryChargePaisa: 0, discountPaisa: 0, requiresReview: true,
      })}>Enter manually instead</button>
    </form>
    {parsed && <form key={String(editingOrder?.id || "new-order")} className="card form-stack order-form" onSubmit={createOrder}><h2>{editingOrder ? "Edit pending order" : "Review and save order"}</h2>
      <div className="form-grid"><label>{t.name}<input name="customerName" defaultValue={parsed.customer.name || ""} required /></label>
        <label>{t.phone}<input name="customerPhone" defaultValue={parsed.customer.phone || ""} required onBlur={(event) => void checkRisk(event.target.value)} /></label>
        <label className="full-field">{t.address}<input name="customerAddress" defaultValue={parsed.customer.address || ""} /></label>
        <label>{t.name} / item<input name="manualName" placeholder="Unmatched item or add another" /></label>
        <label>Quantity<input name="manualQuantity" type="number" min="1" /></label>
        <label>Price (৳)<input name="manualPrice" type="number" min="0" step="0.01" /></label>
        <label>Delivery charge (৳)<input name="delivery" type="number" min="0" step="0.01" defaultValue={paisaToTakaInput(parsed.deliveryChargePaisa)} /></label>
        <label>Seller delivery cost (৳)<input name="deliveryCost" type="number" min="0" step="0.01" defaultValue={paisaToTakaInput(parsed.deliveryCostPaisa || 0)} /></label>
        <label>Discount (৳)<input name="discount" type="number" min="0" step="0.01" defaultValue={paisaToTakaInput(parsed.discountPaisa)} /></label>
      </div>
      {risk && <div className="risk-card"><strong>Customer risk: {risk.label}</strong><span>{risk.returnedOrders} returns / {risk.completedOrders} completed · {Math.round(risk.returnRate * 100)}%</span></div>}
      <div className="parsed-items">{parsed.items.map((item, index) => <div key={`${item.name}-${index}`} className={!item.matched ? "parsed-item unmatched" : "parsed-item"}>
        <span>{item.name} · ×{item.quantity}</span>
        {item.productId && variants.some((variant) => variant.product_id === item.productId) && <label>Variant
          <select value={variantSelections[item.productId] || ""} onChange={(event) =>
            setVariantSelections({ ...variantSelections, [item.productId!]: event.target.value })}>
            <option value="">No variant</option>{variants.filter((variant) => variant.product_id === item.productId).map((variant) =>
              <option key={variant.id} value={variant.id}>{[variant.size, variant.color].filter(Boolean).join(" / ") || variant.sku} · stock {variant.stock}</option>)}
          </select></label>}
        <small>{item.matched ? "Matched catalog product" : "Unmatched — confirm or add manually"}</small></div>)}</div>
      <div className="form-actions"><button type="button" className="quiet" onClick={() => { setParsed(null); setEditingOrder(null); setChat(""); }}>{t.cancel}</button>
        <button className="primary" disabled={busy}>{busy ? t.saving : editingOrder ? "Update order" : t.save}</button></div>
    </form>}
    {selectedOrder && <div className="card form-stack"><div className="page-heading"><h2>Order detail</h2>
      <button className="quiet" onClick={() => setSelectedOrder(null)}>Close</button></div>
      <p><strong>{String(selectedOrder.customer_name)}</strong> · {String(selectedOrder.customer_phone)} · {String(selectedOrder.status)}</p>
      <form className="form-row" onSubmit={(event) => void saveCourier(event)}>
        <label>Courier<input name="courierName" maxLength={120} defaultValue={String(selectedOrder.courier_name || "")} /></label>
        <label>Tracking number<input name="trackingNumber" maxLength={120} defaultValue={String(selectedOrder.tracking_number || "")} /></label>
        <button className="secondary">Save tracking</button>
      </form>
      <div className="parsed-items">{(selectedOrder.items as Record<string, unknown>[]).map((item, index) =>
        <div key={`${String(item.product_name)}-${index}`} className="parsed-item"><span>{String(item.product_name)} × {String(item.quantity)}</span>
          <small>{formatPaisa(Number(item.unit_price_paisa))} ৳</small></div>)}</div>
      <div className="parsed-items">{(selectedOrder.history as Record<string, unknown>[]).map((item, index) =>
        <small key={`${String(item.new_status)}-${index}`}>{String(item.new_status)} · {String(item.changed_at)}</small>)}</div>
    </div>}
    <div className="order-filters">
      <label>{t.search}<input value={search} onChange={(event) => { setSearch(event.target.value); setOrderPage(0); }} /></label>
      <label>{t.status}<select value={orderStatus} onChange={(event) => { setOrderStatus(event.target.value); setOrderPage(0); }}>
        <option value="">All statuses</option>{["PENDING", "CONFIRMED", "SHIPPED", "DELIVERED", "RETURNED", "CANCELLED"].map((status) =>
          <option key={status} value={status}>{status}</option>)}</select></label>
      <label>From<input type="date" value={fromDate} onChange={(event) => { setFromDate(event.target.value); setOrderPage(0); }} /></label>
      <label>To<input type="date" value={toDate} onChange={(event) => { setToDate(event.target.value); setOrderPage(0); }} /></label>
    </div>
    <div className="card table-card"><div className="table-scroll"><table><thead><tr><th>Customer</th><th>{t.status}</th><th>Total (৳)</th><th>Actions</th></tr></thead>
      <tbody>{orders.map((order) => <tr key={order.id}><td><button className="text-button inline-button" onClick={() => void viewOrder(order)}>{order.customer_name}</button><small>{order.customer_phone}</small></td>
        <td><span className="status-pill">{order.status}</span></td>
        <td>{formatPaisa(order.subtotal_paisa - order.discount_paisa + order.delivery_charge_paisa)}</td>
        <td className="actions"><button className="small-button" onClick={() => void viewOrder(order)}>Details</button>
          {order.status === "PENDING" && <button className="small-button" onClick={() => void viewOrder(order, true)}>Edit</button>}
          <button className="small-button" onClick={() => void printSlip(order)}>{t.print}</button>
          {order.status === "PENDING" && <><button className="small-button" onClick={() => void transition(order, "CONFIRMED")}>{t.confirm}</button>
            <button className="small-button" onClick={() => void transition(order, "CANCELLED")}>Cancel</button></>}
          {order.status === "CONFIRMED" && <><button className="small-button" onClick={() => void transition(order, "SHIPPED")}>{t.ship}</button>
            <button className="small-button" onClick={() => void transition(order, "CANCELLED")}>Cancel</button></>}
          {order.status === "SHIPPED" && <><button className="small-button" onClick={() => void transition(order, "DELIVERED")}>{t.deliver}</button>
            <button className="small-button" onClick={() => void transition(order, "RETURNED")}>{t.return}</button></>}
        </td></tr>)}
      {!orders.length && <tr><td colSpan={4} className="empty">No orders yet</td></tr>}</tbody></table></div></div>
    <div className="pagination"><span>{totalOrders ? `${orderPage * 20 + 1}–${Math.min((orderPage + 1) * 20, totalOrders)} of ${totalOrders}` : "0 orders"}</span>
      <div><button className="small-button" disabled={orderPage === 0} onClick={() => setOrderPage(orderPage - 1)}>Previous</button>
        <button className="small-button" disabled={(orderPage + 1) * 20 >= totalOrders} onClick={() => setOrderPage(orderPage + 1)}>Next</button></div>
    </div>
  </section>;
}

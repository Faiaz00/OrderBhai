import type { User } from "firebase/auth";

const baseUrl = import.meta.env.VITE_API_BASE_URL || "http://localhost:8080/api/v1";
export const localMode = import.meta.env.VITE_LOCAL_MODE === "true";
let activeShopId = "";

export function getLocalAuthToken() {
  return localStorage.getItem("orderbhai.localAuthToken") || "";
}

export function setLocalAuthToken(token: string) {
  localStorage.setItem("orderbhai.localAuthToken", token);
}

export function clearLocalAuthToken() {
  localStorage.removeItem("orderbhai.localAuthToken");
}

export function setActiveShop(id: string) {
  activeShopId = id;
  if (id) localStorage.setItem("orderbhai.shopId", id);
  else localStorage.removeItem("orderbhai.shopId");
}

export function getActiveShop() {
  return activeShopId || localStorage.getItem("orderbhai.shopId") || "";
}

export async function api<T>(user: User | null, path: string, init: RequestInit = {}): Promise<T> {
  if (!localMode && !user) throw new Error("Sign in is required");
  const headers = new Headers(init.headers);
  if (user) {
    const token = await user.getIdToken();
    headers.set("Authorization", `Bearer ${token}`);
  }
  if (localMode && !user) {
    const token = getLocalAuthToken();
    if (token) headers.set("Authorization", `Bearer ${token}`);
  }
  headers.set("Content-Type", "application/json");
  const shopId = getActiveShop();
  if (shopId) headers.set("X-Shop-Id", shopId);
  const response = await fetch(`${baseUrl}${path}`, { ...init, headers });
  if (response.status === 204) return undefined as T;
  if (response.ok && response.headers.get("content-type")?.includes("text/csv")) {
    return await response.text() as T;
  }
  const body = await response.json().catch(() => null) as
    | { code?: string; message?: string; fieldErrors?: Record<string, string> }
    | T
    | null;
  if (!response.ok) {
    const error = body as { code?: string; message?: string; fieldErrors?: Record<string, string> } | null;
    const exception = new Error(error?.message || `Request failed (${response.status})`);
    Object.assign(exception, { code: error?.code, fieldErrors: error?.fieldErrors, status: response.status });
    throw exception;
  }
  return body as T;
}

export type Shop = { id: string; name: string; role: "OWNER" | "STAFF" };
export type Product = {
  id: string; name: string; sku: string | null; selling_price_paisa: number;
  cost_price_paisa: number; stock: number; low_stock_threshold: number; photo_url: string | null;
};
export type Customer = { id: string; name: string; phone: string; address: string | null };
export type Order = {
  id: string; status: string; subtotal_paisa: number; discount_paisa: number;
  delivery_charge_paisa: number; created_at: string; customer_name: string; customer_phone: string;
};

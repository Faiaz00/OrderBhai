# OrderBhai: Implementation Plan

Version 1.0 · October 2026 · Companion to the F-Commerce Order Manager Production Specification

## 1. Purpose and how to use this plan

This plan tells the developer what to build, in what order, and how to know each piece is finished. It follows the priorities in the specification: **P0** (MVP), **P1** (needed before charging customers), **P2** (post-launch). Every task has an ID, an owner tag (BE = backend, FE = frontend, OPS = infrastructure), a rough estimate in working days, and its dependencies.

Estimates are planning guesses for an experienced developer and should be revisited after Phase 0. Total effort is roughly 30-35 working days for one full-stack developer, or about 4-5 calendar weeks for a backend and a frontend developer working in parallel.

## 2. Key decisions and assumptions

| Topic | Decision |
| --- | --- |
| Frontend | React + TypeScript + Vite + Tailwind + shadcn/ui, generated first with Lovable and then maintained by the developer. This replaces Next.js from the original spec because Lovable outputs Vite apps. A single-page app is sufficient since all screens sit behind login. |
| Backend | Spring Boot (Java 21), REST API under `/api/v1`, Spring Security as an OAuth2 resource server validating Firebase ID tokens |
| Database | PostgreSQL with Flyway migrations |
| Auth | Firebase Authentication (email and Google); the backend never stores passwords |
| Files | Cloudinary for product photos and shop logos, using signed uploads |
| Email | Brevo transactional API |
| AI | One server-side LLM call for chat-to-order parsing; the provider key lives only in backend environment variables |
| Hosting | Render: static site for the frontend, web service for the API, managed PostgreSQL |
| Money | Integers in paisa everywhere; formatted only in the UI |
| Multi-tenancy | Single database, every business table has `shop_id`, enforced on every query |
| Payments | Manual activation of paid plans by an admin for the first customers; bKash/Nagad/SSLCommerz integration comes later in Phase 2 |

**Open items to confirm before starting:** which LLM provider to use for chat parsing, the final product name and domain, whether Bangla UI strings are supplied by the owner or drafted by the developer, and which legal adviser will review the privacy policy.

## 3. Target architecture

- **Browser (React SPA)** signs in with the Firebase SDK, receives an ID token, and sends it as a Bearer token on every API call.
- **Spring Boot API** verifies the token, resolves the user and active shop, applies role checks, and runs business logic.
- **PostgreSQL** stores all shop data. Access always goes through repositories that filter by `shop_id`.
- **External services:** Cloudinary (images), Brevo (email), LLM provider (chat parsing), Firebase (identity).
- **Scheduled jobs inside the API:** low-stock checks, plan-limit warnings, and later renewal reminders.

Package layout for the backend: `auth`, `shop`, `product`, `customer`, `order`, `report`, `billing`, `notification`, `ai`, `admin`, `common` (errors, pagination, money, phone utilities).

## 4. Repository and environment setup

Use two repositories (or one monorepo with `/web` and `/api`). Branch model: `main` (production), `develop` (staging), short-lived feature branches with pull requests and at least a self-review checklist.

| Environment | Purpose | Notes |
| --- | --- | --- |
| Local | Development | Docker Compose with PostgreSQL; Firebase project for development |
| Staging | Testing before release | Auto-deploys from `develop`; separate database and Firebase project |
| Production | Real users | Auto-deploys from `main`; paid always-on Render instance; daily backups |

Secrets (database URL, Firebase service account, Cloudinary, Brevo, LLM key) live only in Render environment variables, never in the repository.

## 5. Phase overview

| Phase | Goal | Estimate | Exit criteria |
| --- | --- | --- | --- |
| 0. Foundation | Repos, CI/CD, auth skeleton, database baseline | 4 days | A logged-in user can call a protected endpoint on staging |
| 1. MVP (P0) | Working core product on staging | 12-14 days | Full happy path works end to end on a real phone |
| 2. Sellable (P1) | Safe and billable for real customers | 10-12 days | Pilot sellers can pay, invite staff, and rely on backups |
| 3. Launch hardening | Quality, security, legal, monitoring | 4-5 days | Launch checklist fully ticked |
| 4. Post-launch (P2) | Retention features | Ongoing | Driven by pilot feedback |

## 6. Phase 0: Foundation (about 4 days)

| ID | Task | Owner | Est. | Depends on |
| --- | --- | --- | --- | --- |
| 0.1 | Create repositories, branch protection, PR template, code formatting and linting rules | OPS | 0.5 | none |
| 0.2 | Spring Boot project skeleton, Flyway, health endpoint, global error handler returning `{code, message, fieldErrors}`, pagination helper `{items, page, pageSize, total}` | BE | 1 | 0.1 |
| 0.3 | Docker Compose for local PostgreSQL; baseline migration with `users`, `shops`, `shop_members` | BE | 0.5 | 0.2 |
| 0.4 | Firebase project setup (dev, staging, prod); Spring Security resource server validating ID tokens; `POST /auth/session` that creates the user record on first login | BE | 1 | 0.2 |
| 0.5 | Import the Lovable-generated frontend, wire the auth service interface to Firebase, configure `VITE_API_BASE_URL` | FE | 1 | 0.4 |
| 0.6 | GitHub Actions: build and test on every PR; deploy `develop` to Render staging | OPS | 1 | 0.2, 0.5 |
| 0.7 | Render services and managed PostgreSQL for staging; environment variables configured | OPS | 0.5 | 0.6 |

**Done when:** a user can sign up, log in, and get a response from a protected endpoint on the staging URL.

## 7. Phase 1: MVP, all P0 items (about 12-14 days)

Build in vertical slices so something usable exists after each workstream. The frontend already exists as a mock-backed app, so frontend tasks here mean replacing mock calls with real API calls and fixing gaps.

### 7.1 Shop workspace and tenancy

| ID | Task | Owner | Est. | Depends on |
| --- | --- | --- | --- | --- |
| 1.1 | Shop creation endpoint and onboarding flow; link the creator as Owner in `shop_members` | BE | 1 | 0.4 |
| 1.2 | Tenant guard: a request filter or base repository that injects the user's active `shop_id` and rejects cross-shop access; add an automated test proving shop A cannot read shop B | BE | 1 | 1.1 |
| 1.3 | Connect onboarding screen and shop context in the frontend | FE | 0.5 | 1.1 |

### 7.2 Products and stock

| ID | Task | Owner | Est. | Depends on |
| --- | --- | --- | --- | --- |
| 1.4 | Migration and CRUD for `products` (name, SKU, selling and cost price in paisa, stock, low-stock threshold, photo URL, soft delete) | BE | 1.5 | 1.2 |
| 1.5 | Cloudinary signed-upload endpoint with file type and size limits | BE | 0.5 | 1.4 |
| 1.6 | Connect Products screens, including photo upload | FE | 1 | 1.4, 1.5 |

### 7.3 Customers and risk

| ID | Task | Owner | Est. | Depends on |
| --- | --- | --- | --- | --- |
| 1.7 | Phone normalization utility (`+8801XXXXXXXXX`) with unit tests for common input formats and invalid numbers | BE | 0.5 | none |
| 1.8 | `customers` table and endpoints; auto-create or match by normalized phone within the shop | BE | 1 | 1.2, 1.7 |
| 1.9 | Risk calculation and `GET /customers/risk?phone=` returning label, counts, and return rate using the rules in section 11 | BE | 1 | 1.8 |
| 1.10 | Connect Customers screens and the live risk card on the order form | FE | 1 | 1.9 |

### 7.4 Orders

| ID | Task | Owner | Est. | Depends on |
| --- | --- | --- | --- | --- |
| 1.11 | Migrations for `orders`, `order_items`, `order_status_history`; order creation with items, delivery charge, discount, payment method | BE | 2 | 1.4, 1.8 |
| 1.12 | Status transition service enforcing allowed transitions, writing history, and applying stock changes in a single database transaction (see section 11) | BE | 1.5 | 1.11 |
| 1.13 | Order list endpoint with search by name or phone, status and date filters, pagination | BE | 1 | 1.11 |
| 1.14 | Courier slip endpoint returning slip data (or a PDF) for A6 printing | BE | 0.5 | 1.11 |
| 1.15 | Connect Orders list, New/Edit order, Order detail, and print slip in the frontend | FE | 2 | 1.11-1.14 |

### 7.5 AI chat-to-order

| ID | Task | Owner | Est. | Depends on |
| --- | --- | --- | --- | --- |
| 1.16 | `POST /orders/parse-chat`: send the pasted text plus the shop's product names to the LLM with a strict JSON output schema; validate the JSON; match items to catalog products; return unmatched items flagged | BE | 1.5 | 1.4 |
| 1.17 | Safeguards: input length cap, per-shop rate limit, monthly cap by plan, timeout, and a graceful failure message so manual entry always works | BE | 0.5 | 1.16 |
| 1.18 | Connect the chat paste box; pre-fill the form and highlight unmatched items; never auto-save | FE | 0.5 | 1.16 |

### 7.6 Dashboard, profit, and plan limit

| ID | Task | Owner | Est. | Depends on |
| --- | --- | --- | --- | --- |
| 1.19 | `GET /reports/summary`: orders, revenue, and profit for today and the month, plus counts by status | BE | 1 | 1.11 |
| 1.20 | Free-plan limit: reject order number 31 in a calendar month with a typed error the UI can turn into an upgrade prompt; expose usage in `GET /billing/plan` | BE | 0.5 | 1.11 |
| 1.21 | Connect Dashboard and plan usage bar | FE | 1 | 1.19, 1.20 |

### 7.7 Deploy and verify the MVP

| ID | Task | Owner | Est. | Depends on |
| --- | --- | --- | --- | --- |
| 1.22 | Deploy to staging; run the manual happy-path script on two real Android phones | OPS | 0.5 | all above |
| 1.23 | Fix defects found in testing | BE/FE | 1 | 1.22 |

**Phase 1 exit criteria:** sign up, create shop, add product, paste a chat, save the order, see the risk label, confirm the order (stock drops), print the slip, mark it returned (stock restores), and see correct profit on the dashboard.

## 8. Phase 2: Sellable, P1 items (about 10-12 days)

| ID | Task | Owner | Est. | Depends on |
| --- | --- | --- | --- | --- |
| 2.1 | Staff roles: invite by email through Brevo, accept-invite flow, Owner and Staff permission checks on every endpoint | BE/FE | 2 | Phase 1 |
| 2.2 | Product variants (size and color) with separate stock, and updates to order items and stock logic | BE/FE | 2 | Phase 1 |
| 2.3 | Order extras: CSV export, bulk status update, courier name and tracking number | BE/FE | 1.5 | Phase 1 |
| 2.4 | Ad spend: table, endpoints, entry screen, and net profit after ads in reports | BE/FE | 1.5 | Phase 1 |
| 2.5 | Shared risk pool: `risk_outcomes` table storing only a salted hash of the phone number, outcome, and date; blend pool data into the risk label; seller opt-out setting | BE/FE | 2 | 1.9 |
| 2.6 | Customer notes and block list | BE/FE | 1 | 1.8 |
| 2.7 | Notifications through Brevo: welcome, low-stock, and plan-limit warning emails, using scheduled jobs | BE | 1.5 | Phase 1 |
| 2.8 | Billing: plans and subscriptions tables, paid plan limits and seat limits, admin page to activate or change plans manually | BE/FE | 2 | Phase 1 |
| 2.9 | Online payment collection through bKash, Nagad, or SSLCommerz (start the merchant account application early because approvals can take time) | BE/FE | 3 | 2.8 |
| 2.10 | Internal admin area: list shops, change plan, suspend account, restricted to an admin role | BE/FE | 1 | 2.8 |
| 2.11 | Password reset and email verification flows | FE | 0.5 | Phase 0 |

**Phase 2 exit criteria:** a pilot seller can pay, invite a staff member, track ad spend, and export orders, with plan limits enforced on the server.

## 9. Phase 3: Launch hardening (about 4-5 days)

| ID | Task | Owner | Est. |
| --- | --- | --- | --- |
| 3.1 | Security review: tenant isolation tests on every endpoint, rate limiting, CORS restricted to the production domain, upload validation, dependency vulnerability scan | BE | 1 |
| 3.2 | Production environment: paid always-on Render instance, custom domain, SSL, automated daily database backups, and one tested restore | OPS | 1 |
| 3.3 | Monitoring: error tracking (such as Sentry) on frontend and backend, uptime check on the health endpoint, structured logs, alert emails to the owner | OPS | 0.5 |
| 3.4 | Audit log for status changes, deletions, and plan changes | BE | 0.5 |
| 3.5 | Data export and account deletion on request | BE | 1 |
| 3.6 | Terms of Service and Privacy Policy pages, reviewed by a local legal adviser | Owner | 1 |
| 3.7 | Load test of the order list and risk check endpoints at expected pilot volume, plus slow query review | BE | 0.5 |
| 3.8 | Full regression run on two real Android phones; fix remaining issues | FE/BE | 1 |

## 10. Phase 4: Post-launch, P2 items

- Daily summary email to owners
- Trends: top products, repeat customers, return-rate over time
- Automated renewal reminders and a grace period for expired plans
- Courier integrations (only after asking pilot users which courier they need)
- Improvements driven by pilot feedback

## 11. Business logic reference (implement exactly)

**Money:** store integers in paisa; never use floating point.

**Phone normalization:** accept `01XXXXXXXXX`, `8801XXXXXXXXX`, and `+8801XXXXXXXXX`; output `+8801XXXXXXXXX`; reject numbers that are not valid Bangladeshi mobile formats.

**Status transitions:** Pending → Confirmed → Shipped → Delivered; Shipped → Returned; Pending or Confirmed → Cancelled. Reject any other transition and write a history row for every change with timestamp and user.

**Stock:** decrease when an order becomes Confirmed; restore when it becomes Returned or Cancelled. Block confirmation when stock is insufficient and return which items are short. Run the status change and stock update in one transaction, with locking to avoid two orders taking the last unit.

**Order profit:** (selling price × quantity) − discount − (cost price × quantity) − delivery cost borne by the seller. For a Returned order, profit equals the negative of the delivery cost plus any return shipping.

**Net profit:** sum of order profits in the date range minus ad spend in the same range.

**Risk label:** fewer than 2 past orders is "New"; return rate under 20% is Low; 20% to 40% is Medium; above 40% is High. Return the counts used so the UI can explain the label.

**Plan limit:** the Free plan allows 30 orders per calendar month; warn at 80%, block at 100% with a typed error.

**Shared risk pool:** store only a salted hash of the phone number, the outcome, and the date. Never store names or addresses in the pool.

## 12. Definition of done and testing

A task is done when it meets all of these:

- Code reviewed and merged to `develop`
- Unit tests cover business rules; integration tests cover the endpoint
- Input validation and consistent error responses are in place
- Tenant isolation holds (the endpoint cannot return another shop's data)
- Works on a 360px-wide phone screen in both Bangla and English
- Deployed to staging and checked there

**Required automated tests:** profit calculation, stock changes and transitions, plan limit, phone normalization, risk label thresholds, and cross-shop access denial.

**Manual test script (run before every release):** sign up, create shop, add product with photo, paste chat, review and save order, check risk card, confirm order, print slip, mark as returned with a reason, verify stock and profit, hit the plan limit, switch language.

## 13. Risks and mitigations

| Risk | Impact | Mitigation |
| --- | --- | --- |
| Pathao Commerce already covers risk scoring or AI order entry | Weak differentiation | Check its feature list and pricing before Phase 2; adjust positioning toward whatever it lacks |
| AI parsing is inaccurate on informal Bangla or Banglish chats | Poor first impression | Always require seller review; collect failed examples from pilots to improve the prompt |
| AI cost grows with usage | Margin erosion | Per-shop caps and rate limits tied to the plan |
| Cross-tenant data leak | Severe trust and legal damage | Central tenant guard plus automated isolation tests in CI |
| Payment gateway approval is slow | Delayed billing | Start merchant applications in Phase 1; use manual plan activation meanwhile |
| Render free tier sleeps and stalls scheduled jobs | Missed emails and slow first load | Paid always-on instance in production |
| Handling personal data without legal review | Compliance exposure | Legal review in task 3.6 before public launch |
| Frontend generated by Lovable becomes hard to maintain | Slower changes | Keep components small, keep the API layer separate, and refactor large files early in Phase 0 |

## 14. Handover checklist

Give the developer these items on day one:

- The Production Specification document
- This implementation plan
- The Lovable project or its GitHub repository, with `docs/API_CONTRACT.md`
- Admin access to Firebase, Cloudinary, Brevo, Render, and the domain registrar
- The LLM provider account and API key
- Brand assets (logo, colors) and the Bangla copy, if available
- A named person who answers product questions within one working day

## 15. Suggested milestone calendar (one full-stack developer)

| Week | Focus |
| --- | --- |
| 1 | Phase 0, then shop workspace, products, customers |
| 2 | Orders, status transitions, slip, chat-to-order |
| 3 | Dashboard, plan limit, MVP testing and fixes; staff roles begin |
| 4 | Variants, ad spend, order extras, notifications |
| 5 | Shared risk pool, billing, admin area |
| 6 | Payment gateway, hardening, legal pages, backups, monitoring |
| 7 | Pilot launch with 5-10 sellers, then fix and iterate |

With two developers working in parallel, compress this to about four to five weeks, with the backend developer starting each workstream a few days ahead of the frontend.

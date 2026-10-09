# OrderBhai Task List

## Phase 0 — Foundation

- [ ] 0.1 Create repositories, branch protection, PR template, and lint/format rules
- [x] 0.2 Set up Spring Boot skeleton, Flyway, health endpoint, global error handling, and pagination helper
- [x] 0.3 Add Docker Compose for local PostgreSQL and baseline migration for users, shops, and shop_members
- [x] 0.4 Configure Firebase auth and Spring Security resource server; add POST /auth/session flow
- [x] 0.5 Import the Lovable frontend, integrate Firebase auth, and configure VITE_API_BASE_URL
- [x] 0.6 Set up CI build/test workflow; staging deployment remains pending
- [ ] 0.7 Provision Render staging services and PostgreSQL; configure environment variables

## Phase 1 — MVP (P0)

### 1. Shop workspace and tenancy
- [x] 1.1 Build shop creation and onboarding flow; link creator as Owner
- [x] 1.2 Add tenant guard / cross-shop access protection and automated isolation test
- [x] 1.3 Connect onboarding screen and shop context in frontend

### 2. Products and stock
- [x] 1.4 Create products migration and CRUD with SKU, pricing, stock, low-stock threshold, photo URL, soft delete
- [x] 1.5 Add Cloudinary signed-upload endpoint with file constraints
- [x] 1.6 Connect products screens and photo upload in frontend

### 3. Customers and risk
- [x] 1.7 Add phone normalization utility and unit tests
- [x] 1.8 Create customers table and endpoints; auto-match by normalized phone
- [x] 1.9 Build risk calculation and GET /customers/risk?phone=
- [x] 1.10 Connect customer screens and live risk card in frontend

### 4. Orders
- [x] 1.11 Add orders/order_items/order_status_history migrations and order creation logic
- [x] 1.12 Implement status transition service with validation, history, and stock transaction safety
- [x] 1.13 Add order list endpoint with filters, search, and pagination
- [x] 1.14 Build courier slip endpoint for A6 printing
- [x] 1.15 Connect frontend order list, new/edit order flow, detail page, and print slip

### 5. AI chat-to-order
- [x] 1.16 Implement POST /orders/parse-chat with LLM parsing and JSON validation
- [x] 1.17 Add safeguards: length cap, rate limiting, monthly cap, timeout, graceful fallback
- [x] 1.18 Connect chat paste UI, prefill form, highlight unmatched items, no auto-save

### 6. Dashboard, profit, and plan limit
- [x] 1.19 Implement GET /reports/summary for today/month metrics and status counts
- [x] 1.20 Enforce plan-based order limit and expose usage in GET /billing/plan
- [x] 1.21 Connect dashboard and usage bar in frontend

### 7. Deploy and verify MVP
- [ ] 1.22 Deploy to staging and run manual happy-path testing on real Android devices
- [ ] 1.23 Fix defects found during testing

## Phase 2 — Sellable (P1)

- [x] 2.1 Staff roles: invite-by-email, accept invite flow, Owner/Staff permission checks
- [x] 2.2 Product variants with size/color and updated stock logic
- [x] 2.3 Order extras: CSV export, bulk status update, courier name and tracking number
- [x] 2.4 Ad spend tracking and net profit after ads
- [x] 2.5 Shared risk pool with salted hash storage and opt-out (requires a shared salt)
- [x] 2.6 Customer notes and block list
- [x] 2.7 Brevo notifications for welcome, low-stock, and plan-limit warnings
- [x] 2.8 Billing: plans/subscriptions, paid plan limits, admin plan activation
- [ ] 2.9 Online payment provider checkout/webhooks (requires vendor accounts, credentials, and verification)
- [x] 2.10 Internal admin area to manage shops and plans
- [x] 2.11 Password reset and email verification flow

## Phase 3 — Launch Hardening

- [ ] 3.1 Security review: tenant isolation, rate limiting, CORS, upload validation, dependency scan
- [ ] 3.2 Production environment: paid Render, domain/SSL, backups, restore test
- [ ] 3.3 Add monitoring and alerting
- [x] 3.4 Audit logging for status changes, deletions, and plan changes
- [x] 3.5 Data export and account deletion flow
- [ ] 3.6 Terms and Privacy Policy review with legal adviser
- [ ] 3.7 Load test and slow-query review
- [ ] 3.8 Full regression check on real devices and fix remaining issues

## Phase 4 — Post-launch (P2)

- [x] 4.1 Daily summary email to owners (requires Brevo configuration)
- [x] 4.2 Trends: top products, repeat customers, return-rate over time
- [x] 4.3 Automated renewal reminders and grace period (requires Brevo configuration for reminders)
- [ ] 4.4 Courier integrations based on pilot feedback
- [x] 4.5 Feedback capture for pilot follow-up

## Business Rules to Implement

- [x] Money stored in paisa integers only; seller-facing money fields convert taka to paisa
- [x] Phone normalization for Bangladeshi mobile numbers
- [x] Status transitions and stock updates in one transaction
- [x] Profit and net profit calculation
- [x] Risk label thresholds and UI explanation values
- [x] Free plan limit enforcement
- [x] Cross-shop data isolation

## Definition of Done

- [ ] Code reviewed and merged to develop
- [ ] Unit tests cover business rules
- [ ] Integration tests cover endpoints
- [ ] Tenant isolation enforced
- [ ] Works on 360px mobile layouts in Bangla and English
- [ ] Deployed to staging and verified

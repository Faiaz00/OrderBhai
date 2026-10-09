# OrderBhai

OrderBhai is an order-management app for F-commerce sellers. It helps sellers manage products, stock, customers, orders, delivery, and business reporting from a mobile-friendly interface.

> **Project status:** Core Phase 1–4 workflows are implemented. External services, pricing, legal review, deployment, backups, load testing, and real-device checks still require project-specific setup. See the [implementation plan](./OrderBhai%20Implementation%20Plan.md) and [task list](./OrderBhai%20Task%20List.md).

## Planned features

- Shop workspaces with strict separation of each shop's data
- Product catalog, stock management, and product photos
- Customer records and order-risk indicators
- Order entry, status tracking, stock updates, and courier slips
- Optional chat-to-order parsing, with seller review before saving
- Dashboard reporting, profit calculations, and plan limits
- Staff invites, plan/subscription records, admin activation, audit exports, feedback, trend/net-profit reports, and notifications

## Planned technology

| Area | Technology |
| --- | --- |
| Web app | React, TypeScript, Vite, Tailwind CSS, shadcn/ui |
| API | Java 21, Spring Boot, Spring Security |
| Database | PostgreSQL with Flyway migrations |
| Authentication | Local PostgreSQL-backed email/password sessions for development; Firebase Authentication and Firebase ID token validation outside the local profile |
| Product images | Cloudinary signed uploads |
| Email | Brevo transactional API |
| Hosting | Render |

The LLM integration uses a configurable OpenAI-compatible chat-completions endpoint so the provider can be selected through server-side configuration.

## Repository layout

```text
.
├── api/                 # Spring Boot REST API and Flyway migrations
├── web/                 # React + TypeScript single-page app
├── infra/               # Docker Compose local environment
├── task-descriptions/   # Task briefs
├── OrderBhai Implementation Plan.md
└── OrderBhai Task List.md
```

## Getting started

Use Node.js 22 and Docker Compose. For local development, set `VITE_LOCAL_MODE=true` and `SPRING_PROFILES_ACTIVE=local` in `.env`; create an account from the sign-in screen and its password/session are stored securely in the local PostgreSQL database. The local profile also seeds a demo account (`demo@orderbhai.local` / `Demo1234!`) with a Demo Shop. This demo credential is for local development only. Local authentication is available only under Spring's `local` profile and must never be used in a public deployment. To use Firebase instead, set `VITE_LOCAL_MODE=false`, remove the local Spring profile, and set the Firebase web config and `FIREBASE_PROJECT_ID`. Optional Cloudinary credentials (including a preset restricted to image/jpeg, image/png, and image/webp with a 5 MB maximum) enable product image upload; LLM settings enable chat parsing. Set `BREVO_API_KEY` and a verified `MAIL_FROM_EMAIL` for invitations and scheduled messages. Shared-risk matching is disabled until a unique `SHARED_RISK_SALT` is configured. Payment and courier integrations are intentionally not advertised as live until provider credentials and webhook verification are implemented.

Run the PostgreSQL, API, and web app together:

```sh
cp .env.example .env
SPRING_PROFILES_ACTIVE=local docker compose -f infra/docker-compose.yml up --build
```

Open `http://localhost:5173`. The API is available at `http://localhost:8080/api/v1`; health is at `http://localhost:8080/actuator/health`. Flyway applies schema migrations at API startup.

Outside the `local` Spring profile, the API requires Firebase ID tokens, and every shop-scoped request must carry `X-Shop-Id`. Run backend tests with `cd api && ./mvnw test`. Run the browser smoke journey with `cd web && npm ci && npx playwright install chromium && npm run test:e2e`; it starts the frontend in local mode and verifies product, customer, and order workflows against a deterministic API fixture. Run `npm run build` from `web/` for the frontend type-check and production build. GitHub Actions runs all three checks for pull requests and pushes to `main` or `develop`. In a deployed environment set `SPRING_DATASOURCE_URL` to a JDBC PostgreSQL URL (or `DB_HOST`, `DB_PORT`, and `DB_NAME`), `DATABASE_USERNAME`, `DATABASE_PASSWORD`, `FIREBASE_PROJECT_ID`, `CORS_ALLOWED_ORIGINS`, and the optional integration variables from `.env.example`. Keep secrets only in local ignored `.env` files or managed deployment secrets.

`render.yaml` defines an auto-deployed staging database, API, and static frontend on the `develop` branch. Push the staging code to `develop`, then in Render choose **New → Blueprint** and connect this repository using its root `render.yaml`. The blueprint creates the PostgreSQL database, API, and static site. During setup, provide the same Firebase project ID to the API and frontend and the frontend Firebase web config (`VITE_FIREBASE_API_KEY`, `VITE_FIREBASE_AUTH_DOMAIN`, and `VITE_FIREBASE_APP_ID`). Add the Render frontend hostname to Firebase Authentication's authorized domains. The blueprint configures the API URL, CORS origin, and email-link base URL for the default Render service names; update those values if you rename either service or use a custom domain.

Firebase is required for sign-in. Cloudinary, LLM parsing, email, and shared-risk matching are optional; configure their server-side variables in the API service's Render environment after deployment if needed. Do not set `SPRING_PROFILES_ACTIVE=local` in Render. Verify `https://orderbhai-api.onrender.com/actuator/health`, then open the frontend and test sign-in and core workflows. The free staging PostgreSQL plan is temporary and is not suitable for production data; use a persistent plan and configure backups before production use. A real-device acceptance run still needs to be performed against staging.

## Development workflow

- `main` is intended for production and `develop` for staging.
- Use short-lived feature branches and pull requests with a self-review.
- Add unit tests for business rules and integration tests for API endpoints.
- Verify tenant isolation for every shop-scoped API.
- Test responsive layouts at 360px in both Bangla and English.
- See the [task list](./OrderBhai%20Task%20List.md) for the phased work breakdown and completion checks.

## Current MVP behavior

- Local PostgreSQL-backed email/password authentication and expiring sessions; Firebase-authenticated session sync (verified email required) outside local development
- Shop-scoped product CRUD, variants and stock, product image signing, normalized customer matching, notes, blocklist, and optional shared-risk indicators
- Order create/list/detail, status history, bulk transitions, atomic product/variant stock updates, CSV export, courier tracking fields, and A6 print data
- Chat parsing through a configured OpenAI-compatible endpoint; parser output is validated and never auto-saved
- Daily/monthly sales and profit summaries, trends, ad spend/net profit, subscription-based limits, plan/seat administration, audit and data exports/deletion
- Configurable Brevo invitations, welcome/low-stock/plan-limit notices, daily summaries, and renewal/grace-period reminders
- Feedback collection and draft legal endpoints; online payment processing and live courier API calls remain disabled until vendor integrations are configured and verified

Staging deployment, legal review, real-device happy-path testing, and verification of external Firebase, Cloudinary, Brevo, and LLM credentials still require project-specific setup. Payment gateways and live courier tracking require vendor-specific integrations; the app records configuration/requests without claiming those external actions succeeded.

## Core business rules

- Store money as integer paisa; do not use floating-point values for money.
- Seller-facing money fields and reports use taka; the frontend converts user-entered taka to integer paisa before sending it to the API.
- Normalize valid Bangladeshi mobile numbers to `+8801XXXXXXXXX`.
- Apply order status transitions and associated stock changes in one database transaction.
- Filter all shop-owned data by the active `shop_id`.
- Enforce plan limits on the server.
- Require seller review before a parsed chat order is saved.

## License

This project is licensed under the [MIT License](./LICENSE).

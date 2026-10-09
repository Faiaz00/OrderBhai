# OrderBhai

OrderBhai is an order-management app for F-commerce sellers. It helps sellers manage products, stock, customers, orders, delivery, and business reporting from a mobile-friendly interface.

> **Project status:** Phase 1 MVP implementation is in progress. Configure external service credentials and run the verification steps below before using it in staging or production. See the [implementation plan](./OrderBhai%20Implementation%20Plan.md) and [task list](./OrderBhai%20Task%20List.md).

## Planned features

- Shop workspaces with strict separation of each shop's data
- Product catalog, stock management, and product photos
- Customer records and order-risk indicators
- Order entry, status tracking, stock updates, and courier slips
- Optional chat-to-order parsing, with seller review before saving
- Dashboard reporting, profit calculations, and plan limits
- Staff access, billing, and notifications in later phases

## Planned technology

| Area | Technology |
| --- | --- |
| Web app | React, TypeScript, Vite, Tailwind CSS, shadcn/ui |
| API | Java 21, Spring Boot, Spring Security |
| Database | PostgreSQL with Flyway migrations |
| Authentication | Firebase Authentication and Firebase ID token validation |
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

Use Node.js 22 and Docker Compose, copy `.env.example` to `.env`, and set the development Firebase web config and `FIREBASE_PROJECT_ID`. Optional Cloudinary credentials (including a preset restricted to image/jpeg, image/png, and image/webp with a 5 MB maximum) enable product image upload; the LLM settings enable chat parsing. Without LLM settings, order entry remains available manually.

Run the PostgreSQL, API, and web app together:

```sh
cp .env.example .env
docker compose -f infra/docker-compose.yml up --build
```

Open `http://localhost:5173`. The API is available at `http://localhost:8080/api/v1`; health is at `http://localhost:8080/actuator/health`. Flyway applies schema migrations at API startup.

The API requires Firebase ID tokens, and every shop-scoped request must carry `X-Shop-Id`. For direct builds, run `./mvnw test` from `api/` and `npm ci && npm run build` from `web/`. In a deployed environment set `SPRING_DATASOURCE_URL` to a JDBC PostgreSQL URL (or `DB_HOST`, `DB_PORT`, and `DB_NAME`), `DATABASE_USERNAME`, `DATABASE_PASSWORD`, `FIREBASE_PROJECT_ID`, `CORS_ALLOWED_ORIGINS`, and the optional integration variables from `.env.example`. Keep secrets only in local ignored `.env` files or managed deployment secrets.

`render.yaml` defines an auto-deployed staging database, API, and static frontend on the `develop` branch. Connect the blueprint in Render, populate all `sync: false` Firebase variables, and confirm the Render service names/URLs match the CORS and frontend API settings. A real-device acceptance run still needs to be performed against the resulting staging deployment.

## Development workflow

- `main` is intended for production and `develop` for staging.
- Use short-lived feature branches and pull requests with a self-review.
- Add unit tests for business rules and integration tests for API endpoints.
- Verify tenant isolation for every shop-scoped API.
- Test responsive layouts at 360px in both Bangla and English.
- See the [task list](./OrderBhai%20Task%20List.md) for the phased work breakdown and completion checks.

## Current MVP behavior

- Firebase-authenticated session sync and shop creation with the creator as Owner
- Shop-scoped product and customer APIs, product image signing, normalized phone matching, and customer risk summary
- Order create/list/detail, status history, server-validated status transitions, atomic stock updates, and courier print data
- Chat parsing through a configured OpenAI-compatible endpoint; parser output is validated and never auto-saved
- Daily/monthly sales and profit summary, and server-side free-plan order limit

Staging deployment, real-device happy-path testing, and verification of external Firebase, Cloudinary, and LLM credentials still require project-specific setup.

## Core business rules

- Store money as integer paisa; do not use floating-point values for money.
- Normalize valid Bangladeshi mobile numbers to `+8801XXXXXXXXX`.
- Apply order status transitions and associated stock changes in one database transaction.
- Filter all shop-owned data by the active `shop_id`.
- Enforce plan limits on the server.
- Require seller review before a parsed chat order is saved.

## License

This project is licensed under the [MIT License](./LICENSE).

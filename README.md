# OrderBhai

OrderBhai is a planned order-management app for F-commerce sellers. It is designed to help sellers manage products, stock, customers, orders, delivery, and business reporting from a mobile-friendly interface.

> **Project status:** Planning and repository scaffold only. Application code, local run commands, and deployments have not been added yet. See the [implementation plan](./OrderBhai%20Implementation%20Plan.md) and [task list](./OrderBhai%20Task%20List.md).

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

These are the current planning decisions and may be revised as implementation proceeds. The LLM provider, final product name/domain, Bangla translation ownership, and legal review are still open items.

## Repository layout

```text
.
├── api/                 # Spring Boot REST API
│   └── src/
│       ├── main/
│       │   ├── java/com/orderbhai/
│       │   │   ├── admin/ auth/ billing/ common/ notification/
│       │   │   ├── ai/ customer/ order/ product/ report/ shop/
│       │   └── resources/db/migration/
│       └── test/java/com/orderbhai/
├── web/                 # React + TypeScript single-page app
│   ├── public/
│   └── src/
│       ├── app/ components/ features/
│       └── lib/ services/ types/
├── infra/               # Local and deployment infrastructure
├── OrderBhai Implementation Plan.md
└── OrderBhai Task List.md
```

The `web`, `api`, and `infra` folders currently contain scaffold placeholders; the application and infrastructure files will be added in their planned phases.

## Getting started

There is no runnable application yet. Begin with **Phase 0 — Foundation** in the [implementation plan](./OrderBhai%20Implementation%20Plan.md), which covers the frontend and backend setup, local PostgreSQL, authentication, and staging deployment.

Once implemented, the planned local development environment will use Docker Compose for PostgreSQL, a Firebase development project, and separate web/API applications. Keep service credentials in local environment files that are excluded from Git, and use managed environment variables for deployed environments. Never commit secrets.

## Development workflow

- `main` is intended for production and `develop` for staging.
- Use short-lived feature branches and pull requests with a self-review.
- Add unit tests for business rules and integration tests for API endpoints.
- Verify tenant isolation for every shop-scoped API.
- Test responsive layouts at 360px in both Bangla and English.
- See the [task list](./OrderBhai%20Task%20List.md) for the phased work breakdown and completion checks.

## Core business rules

- Store money as integer paisa; do not use floating-point values for money.
- Normalize valid Bangladeshi mobile numbers to `+8801XXXXXXXXX`.
- Apply order status transitions and associated stock changes in one database transaction.
- Filter all shop-owned data by the active `shop_id`.
- Enforce plan limits on the server.
- Require seller review before a parsed chat order is saved.

## License

This project is licensed under the [MIT License](./LICENSE).

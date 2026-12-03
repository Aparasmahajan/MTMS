# MTMS

A release tracker for NEI change packages: what is loaded where, who signed what off, and
whether prod really holds what passed preprod.

```
MTMS/
├── mtms-backend/    Spring Boot 3.3.5, Java 21, MySQL     :6011
├── mtms-frontend/   Next.js 14 (standalone), proxies /api  :6010 in production, :3000 in dev
└── mtms/            the original single-process app, kept for reference only
```

Nothing runs from `mtms/` and nothing imports from it.

## Running it locally

```bash
cd mtms-backend  && ./mvn.sh spring-boot:run -Dspring-boot.run.profiles=mysql   # :6011
cd mtms-frontend && npm run dev                                                   # :3000
```

The frontend proxies `/api` to `http://127.0.0.1:6011` by default (`API_PROXY_TARGET`, set at
build time). The database schema is created by Flyway on first start; `deploy/bootstrap.sql`
creates the first organisation and super-admin invitation.

This machine has no JDK. Tests run in Docker:

```bash
cd mtms-backend
docker run --rm -v "$PWD":/src -w /src -v mtms-m2:/root/.m2p/repository \
  maven:3.9-eclipse-temurin-21 mvn test
```

End-to-end checks against a running API (`MTMS_E2E_BASE`, `MTMS_E2E_EMAIL`,
`MTMS_E2E_PASSWORD`): `scripts/e2e-sweep.js`, `e2e-shape.js`, `e2e-access.js`, and
`e2e-roles.js`, which runs every edit as every seeded role. `e2e-roles.js` creates roles, users
and sub-modules, so run it only against a throwaway database.

## Deploying

`scripts/release.sh build && scripts/release.sh package && MTMS_HOST=… scripts/release.sh deploy`.
Production runs both programs under pm2 (`ecosystem.config.js`) behind nginx. See
`DEPLOYMENT.md`.

## What is planned

See `PLAN.md`.

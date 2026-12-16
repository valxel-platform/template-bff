# Working on this repo

Built from the Valxel template for the product's backend-for-frontend (Java 21, Spring Security). README.md explains the design; this file is
what to know before changing it.

## Commands

```bash
./gradlew test    # integration tests start Redis in a container (needs Docker)
./gradlew check
```

Run them before you call a change done.

## Where a change goes

| To change | Edit |
| --- | --- |
| Sign-in, sign-out and sessions | `SecurityConfig.java`, `AuthController.java`, `JsonLogout.java` |
| Mobile apps' access | `MobileSecurityConfig.java`, `MinimumVersion.java` |
| Which backend routes it proxies | `src/main/resources/application.yaml` |
| Configuration | `BffProperties.java` |

## Conventions

- Tokens stay on the server; the browser gets a session cookie only.
- Every state-changing request passes the origin check (`OriginCheck.java`).
- Sign-ins are audited (`SignInAudit.java`), ids only.

## Don't edit

- `SignInAudit.java`, `ErrorReports.java`, `FlagCohort*.java`, `TraceResponse.java`: platform code; change it in the template.
- `.github/workflows/security.yml` and `.github/scripts/`: managed by the platform.

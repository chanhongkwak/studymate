# Member/study policy integration tests

Run with Java 21 and Docker Desktop:

```powershell
.\scripts\test-mvp.ps1 -Suite MemberStudy -JavaHome 'C:\Users\User\.jdks\ms-21.0.10'
# Include reservation, wallet, auth, global, MVP and meeting regressions:
.\scripts\test-mvp.ps1 -Suite MemberStudy -IncludeRegression -JavaHome 'C:\Users\User\.jdks\ms-21.0.10'
```

The runner creates a uniquely named PostgreSQL 16 container with tmpfs storage,
waits for readiness, and removes only its own container in `finally`.
This suite uses only `127.0.0.1:15443/member_study_test` and is gated by
`MEMBER_STUDY_PG_TEST=true`. Its datasource overrides the application configuration;
schema creation/deletion is confined to the temporary database. Do not replace
this URL with a development datasource or run unfiltered Gradle tests.

`MemberStudyPolicyPostgresIntegrationTest` has 23 test invocations:

- Invalid signup passwords (null, empty, whitespace) leave no member or wallet.
- Invalid password updates preserve the member row; null keeps the old password;
  changing the password permits the new login and rejects the old login.
- Ongoing leaders cannot delete their account until leadership is transferred,
  the study ends, or the study is deleted. Another ongoing study still blocks
  deletion, including when recruitment is closed.
- Capacity cannot fall below the ACTIVE member count; equality is allowed.
  Historical non-ACTIVE memberships are excluded and the minimum of two remains.
- Account deletion versus study creation, account deletion versus leadership
  transfer, and capacity reduction versus approval each run in both commit orders.

Requests use MockMvc with real JWT authentication and real database transactions.
Concurrency tests hold the first transaction before commit, observe an actual
PostgreSQL lock wait through `pg_stat_activity`, then release it and assert both
HTTP responses and persisted invariants. These six cases exercise specified
interleavings, not every possible concurrent workload. Historical membership rows
are inserted directly only to isolate the ACTIVE-count rule.

Reports: `build/reports/tests/test/index.html` and `build/test-results/test/`.

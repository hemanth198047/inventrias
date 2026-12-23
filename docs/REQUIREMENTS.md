# Requirements (from the brief; what is implemented is in FEATURE_MATRIX)
**Functional:** as listed in PRODUCT_SCOPE. **Non-functional:** modular monolith; Java 21/Spring Boot/PostgreSQL/Flyway; REST with OpenAPI; React + TypeScript PWA; decimal money; ledger as source of truth; secrets outside source control; no unauthorised external actions; honest labelling of simulated features.
**Quality rules:** every behaviour listed as tested has an automated test that was actually run; performance numbers are not claimed unless measured (see PERFORMANCE.md).
**Defaults recorded instead of asked:** one legal entity for now; INR only; Asia/Kolkata; tax-inclusive selling prices; sessions via cookie.

# Browser smoke test

One script, `smoke.mjs`, drives a real Chrome against a **running** copy of the app:
signs in, opens every menu entry, sells one item for cash, closes the till blind, and checks that a bad customers CSV is refused.

It creates its own till, shift and item (names start with `E…` / `SMK-…`), so it can be run repeatedly. It does **not** clean up after itself, so use a demo or throwaway database, never the shop's live one.

```
# 1. start the backend (demo profile) and the frontend (npm run dev), then:
E2E_OWNER_PASSWORD='the-owner-password' npm run e2e
```

| Variable | Meaning |
|---|---|
| `E2E_OWNER_PASSWORD` | required; owner password of the app under test |
| `E2E_BASE_URL` | default `http://127.0.0.1:5173`; use `http://localhost:8080` for the packaged app |
| `E2E_OWNER_USER` | default `owner` |
| `CHROME_PATH` | only if Chrome is not found automatically |
| `E2E_SCREENSHOTS` | a folder; a screenshot is saved there for each failed step |

Requirements: the owner must not be forced to change password (`BOOTSTRAP_OWNER_MUST_CHANGE=false`), two-step sign-in must be off for the owner, and the app needs at least one location and one tax class (the demo profile has both).
Exit code 0 means every step passed. It needs `playwright-core` (installed by `npm install`) but downloads no browser.

## flows.mjs
`npm run e2e:flows` covers the migration and restaurant screens: customer-balance import, sales-history import and archive, table split, bill tabs and moving a bill. Start the backend with `RETAIL_FEATURES_RESTAURANT=true` and demo data first; same variables as above. Also leaves its records behind, so use a throwaway database.

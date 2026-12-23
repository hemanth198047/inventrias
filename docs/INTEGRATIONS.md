# Integrations
All integrations are **sandbox**. The database refuses any mode other than SANDBOX; messages from the sandbox gateway carry provider `sandbox`; stock-push rows are only ever `SANDBOX_RECORDED`. Nothing contacts an outside service.
Webhook: `POST /api/integrations/webhooks/{code}` with headers for event id and timestamp; signature = HMAC-SHA256 of `eventId.timestamp.body` using the secret held in the env var named by the connection; ±5 minutes; duplicate event ids are ignored; unmapped SKUs park the order as NEEDS_ATTENTION. Accepting an order reserves stock all-or-nothing.
Messaging: marketing needs consent; marketing SMS also needs `retail.comms.dlt-registered=true` (the operator must confirm DLT registration; this system cannot check it).
To go live, a real adapter, provider contract and explicit owner approval are needed; none exist.

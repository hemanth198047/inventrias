# Deployment
Local: see README. Compose: copy `.env.example` to `.env`, set `POSTGRES_PASSWORD` and `BOOTSTRAP_OWNER_PASSWORD`, run `docker compose -f infra/docker-compose.yml up -d --build`. The compose file validates (`docker compose config`), but **the images have never been built or run** here. Put a TLS-terminating proxy in front; set `COOKIE_SECURE=true`. Leave `SPRING_PROFILES_ACTIVE` empty in production. Generate `MFA_ENCRYPTION_KEY` (`openssl rand -base64 32`), store it safely and back it up separately from the database dump: without it two-step secrets cannot be read. Flyway migrates on startup. Restore drills: BACKUP_RESTORE.md.

## Optional settings
- `RETAIL_POS_UPI_VPA`: the shop's UPI address, so the counter can show a UPI QR (without it no QR is shown).
- Password reset by email: set `RETAIL_MAIL_ENABLED=true`, `RETAIL_MAIL_FROM`, `RETAIL_PUBLIC_URL` (the address staff open, used in the emailed link) and the SMTP settings `SMTP_HOST`, `SMTP_PORT`, `SMTP_USER`, `SMTP_PASSWORD` (STARTTLS is on by default). Keep these in `.env`, never in source control. The delivery path was tested only against a local test mail listener; send yourself a reset email after setting it up. Email problems never affect the health check.
- Serving over HTTPS (set `COOKIE_SECURE=true`) is needed for the browser to offer installing the app on phones.

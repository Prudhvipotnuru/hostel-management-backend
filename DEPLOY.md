# Deploying Staywise

## Shape

One Render **web service** (Docker) serves the SPA and the API from the same
origin:

```
https://<service>.onrender.com
  ├── /            → React app
  ├── /assets/*    → hashed static files
  └── /api/v1/*    → Spring Boot API
```

Same origin matters: the refresh token is an `HttpOnly` cookie. Split the
frontend onto its own host and that cookie becomes third-party, which Safari
blocks — owners on iPhones would be logged out every 15 minutes.

## 1. Database — Neon, not Render's free Postgres

Render deletes free Postgres **30 days** after creation. Use Neon's free tier
instead (0.5 GB, no expiry):

1. Create a project at neon.tech, region **Singapore**.
2. Copy the connection string and convert it to JDBC form:
   `jdbc:postgresql://<host>/<db>?sslmode=require`

Flyway creates the schema on first boot, so the database starts empty.

## 2. Render service

1. **New → Blueprint**, point it at `hostel-management-backend`. Render reads
   `render.yaml`.
2. Fill the environment variables marked `sync: false` (see `.env.example`):

   | Variable | Value |
   |---|---|
   | `DB_URL` | from Neon, JDBC form |
   | `DB_USERNAME` / `DB_PASSWORD` | from Neon |
   | `HMS_JWT_SECRET` | `openssl rand -base64 48` |
   | `HMS_PROVISIONING_KEY` | `openssl rand -base64 48` |
   | `HMS_FRONTEND_ORIGIN` | `https://<service>.onrender.com` |

3. Deploy. The first build compiles the frontend, then the backend, into one
   image — expect 5–10 minutes.

## 3. Create the first owner

`POST /api/v1/admin/owners` is public but requires the provisioning key:

```bash
curl -X POST https://<service>.onrender.com/api/v1/admin/owners \
  -H "Content-Type: application/json" \
  -H "X-Provisioning-Key: $HMS_PROVISIONING_KEY" \
  -d '{"fullName":"...","email":"...","phoneNumber":"...","password":"..."}'
```

Then sign in at the service URL.

## 4. Check it worked

| Check | Expected |
|---|---|
| `/` | the app loads |
| `/residents/<any-id>` in the address bar | the app loads, not a 404 |
| sign in, reload the page | still signed in (cookie works) |
| Rooms → Room settings | rent fields save |

## Free tier realities

| Limit | Effect |
|---|---|
| Sleeps after 15 min idle | first request takes ~50 s, plus ~20 s Spring Boot boot |
| 512 MB RAM | image runs with `-Xmx320m`; do not raise it |
| No India region | Singapore, ~40–70 ms added |
| No backups | nothing to restore from — see below |

**Backups:** on the free plan nothing protects your data. Before any real
resident data exists, either upgrade (paid Postgres has point-in-time
recovery) or schedule a nightly `pg_dump` somewhere off Render.

## When you start charging

| Stage | Setup | Rough cost |
|---|---|---|
| Demos | Render free + Neon free | ₹0 |
| First paying clients | Render paid web + paid Postgres, custom domain | ~₹1,300/month |
| 10+ hostels | India VPS (DigitalOcean Bangalore / Lightsail Mumbai), Docker Compose + Caddy, or managed Postgres | ~₹1,000–1,500/month |

Move off free as soon as someone pays: a 50-second cold start on a paying
owner's phone reads as "the app is broken".

Buy a domain before the first client (₹800/year). `something.onrender.com`
does not look like a business to trust with rent money.

## Alternative: static site + web service

Cheaper to run and the SPA loads instantly, but **the refresh cookie becomes
third-party** and will fail on Safari. If you want it anyway:

- Build the frontend with `VITE_API_BASE_URL=https://<api>.onrender.com/api/v1`
- Set `HMS_FRONTEND_ORIGIN` to the static site URL
- The refresh cookie needs `SameSite=None; Secure`, and still may be blocked

Verify sign-in persistence on an iPhone before committing to it.

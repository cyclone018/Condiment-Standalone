# Condiment Reports

Players report from the patcher: a mod (its page > **Report mod...**: Broken mod, Malicious mod or Other issue) or a
problem that isn't about one mod (**Tools > Report a problem...**), with a subject, a description and, if they tick the
box, their game logs (network addresses and account IDs are taken out on
the headset first). Reports go to a small inbox on Cloudflare (`worker.js`), where the maintainer picks them up.

## 1. The inbox (once)

A Cloudflare Worker with a D1 database (reports) and a KV namespace (logs), on the free plan. With Node and a
Cloudflare account:

    cd reports
    npx wrangler login
    npx wrangler d1 create condiment-reports                      # database_id -> wrangler.toml
    npx wrangler kv namespace create LOGS                         # id -> wrangler.toml
    npx wrangler d1 execute condiment-reports --remote --file schema.sql
    openssl rand -hex 32 | npx wrangler secret put SALT
    openssl rand -hex 32 | tee /dev/stderr | npx wrangler secret put ADMIN_TOKEN   # keep this: reviewing reports needs it
    npx wrangler deploy                                           # prints https://condiment-reports.<you>.workers.dev

Limits: 10 reports an hour per IP address, a 120-character subject, a 2000-character description, a 4 MB logs zip.
Logs are deleted once the maintainer has downloaded them; the report stays as a record players follow in My reports,
until a daily job removes it 30 days after it's resolved or closed (180 days after it was sent at the latest).
Install ids and IP addresses are stored only as salted hashes.

## 2. Reviewing reports

The maintainer downloads reports with a private review tool, which uses the inbox's admin API with the
ADMIN_TOKEN (see the top of `worker.js`): it lists new reports, downloads their logs (the inbox then deletes them
and keeps the report as a record), and sends back the status and reply players see in My reports.

## 3. Turning the patcher's Report buttons on

Add the inbox address to `quest-ratings.json` in Condiment-Mods:

    "reports": "https://condiment-reports.<you>.workers.dev",

Patchers read it with the ratings, so no patcher release is needed. Remove the line to hide the buttons.

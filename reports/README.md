# Condiment Reports

Players report a mod from the patcher (a mod's page > **Report mod...**): Broken mod, Malicious mod or Other issue,
a short description, and, if they tick the box, their game logs (network addresses and account IDs are taken out on
the headset first). Reports go to a small inbox on Cloudflare (`worker.js`), and **Condiment Review** (`review/`),
a Qt6 app on your PC, downloads them, shows them with their logs, and lets you set Quest ratings and handle pull
requests to Condiment-Mods.

## 1. The inbox (once)

A Cloudflare Worker with a D1 database (reports) and a KV namespace (logs), on the free plan. With Node and a
Cloudflare account:

    cd reports
    npx wrangler login
    npx wrangler d1 create condiment-reports                      # database_id -> wrangler.toml
    npx wrangler kv namespace create LOGS                         # id -> wrangler.toml
    npx wrangler d1 execute condiment-reports --remote --file schema.sql
    openssl rand -hex 32 | npx wrangler secret put SALT
    openssl rand -hex 32 | tee /dev/stderr | npx wrangler secret put ADMIN_TOKEN   # keep this: the review app needs it
    npx wrangler deploy                                           # prints https://condiment-reports.<you>.workers.dev

Limits: 10 reports an hour per IP address, 1000 characters, a 4 MB logs zip. The inbox keeps a report only until
the review app downloads it (logs expire after 90 days regardless). Install ids and IP addresses are stored only as
salted hashes.

## 2. Condiment Review (Qt6, Linux)

Needs Python 3 and PyQt6 (`python-pyqt6` on Arch), git, and the GitHub CLI logged in (`gh auth login`).

    reports/review/install.sh        # adds it to your app launcher and condiment-review to ~/.local/bin

In **Settings**, enter the inbox address and the ADMIN_TOKEN, check the Condiment-Mods folder, then
**Turn it on** under "The Report mod... button for players" and push from **Ratings**. Patchers show the button
once they see the `"reports"` line in quest-ratings.json; no patcher release needed. Turning it off removes the line.

- **Reports**: Get new reports, read what the player wrote and their logs (find, errors only), set a status
  (New, Looking into it, Resolved, Dismissed), keep notes, and **Rate this mod...**.
- **Ratings**: quest-ratings.json: Functional, Borked or Not tested, with the tested version, game build, date and
  why. **Push to GitHub** shows the diff, refuses anything with a private string, and commits as you.
- **Pull requests**: Condiment-Mods' open PRs from mod authors, with their files (anything outside `mods/`, workflow
  or script changes, and mod binaries are flagged), checks and diff. Merge (squash), comment or close.

## 3. Claude's notes

Ask Claude to look at the reports. It uses the command line, which reads the same local database:

    condiment-review pull | list [--all] | show <id> | log <id> [file] [--grep RE] [--tail N]
    condiment-review note <id> <text> | status <id> <status>

Its notes show under "Claude's notes" on each report.

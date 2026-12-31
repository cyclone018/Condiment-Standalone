"""Condiment Review: the part shared by the Qt app (app.py) and the command line (condiment-review <command>).

Reports come from the Cloudflare inbox (../worker.js): pull() downloads them (and their logs) into a local
database, then deletes them from the inbox. Ratings are Condiment-Mods' quest-ratings.json, pushed with git.
Pull requests are Condiment-Mods' open PRs, through the GitHub CLI (gh).

Everything a report holds (text, mod names, logs) was written by a stranger: show it as plain text, never as HTML.
"""
import datetime
import io
import json
import os
import re
import sqlite3
import subprocess
import urllib.error
import urllib.request
import zipfile
from pathlib import Path

CONFIG_DIR = Path(os.environ.get("XDG_CONFIG_HOME", Path.home() / ".config")) / "condiment-review"
DATA_DIR = Path(os.environ.get("XDG_DATA_HOME", Path.home() / ".local/share")) / "condiment-review"
CONFIG = CONFIG_DIR / "config.json"
DEFAULTS = {
    "inbox": "",                                   # https://condiment-reports.<you>.workers.dev
    "token": "",                                   # the inbox's ADMIN_TOKEN
    "mods_repo": str(Path.home() / "Desktop/Condiment-Mods"),
    "github": "cyclone018/Condiment-Mods",
    "git_name": "cyclone018",
    "git_email": "71578464+cyclone018@users.noreply.github.com",
    "private_strings": str(Path.home() / "Desktop/H3VR2_modloader/epic_private/private-strings.txt"),
}
RATINGS = ["functional", "borked", "not tested"]     # what the patcher shows: Functional, Borked, Not Tested (with the why)
STATUSES = ["new", "looking", "resolved", "dismissed"]
STATUS_NAMES = {"new": "New", "looking": "Looking into it", "resolved": "Resolved", "dismissed": "Dismissed"}
KIND_NAMES = {"broken": "Broken mod", "malicious": "Malicious mod", "other": "Other issue", "problem": "Problem (not one mod)"}
RETUBED_INDEX = "https://raw.githubusercontent.com/TimBuckrue/RETUBED-Mods/main/index.json"
UA = "condiment-review"


# ------------------------------------------------------------------ settings
def load_config():
    c = dict(DEFAULTS)
    try:
        c.update(json.loads(CONFIG.read_text(encoding="utf-8")))
    except (OSError, ValueError):
        pass
    return c


def save_config(c):
    CONFIG_DIR.mkdir(parents=True, exist_ok=True)
    tmp = CONFIG.with_suffix(".part")
    tmp.write_text(json.dumps(c, indent=2), encoding="utf-8")
    os.chmod(tmp, 0o600)                           # holds the inbox token
    tmp.replace(CONFIG)


# ------------------------------------------------------------------ local reports
def db():
    DATA_DIR.mkdir(parents=True, exist_ok=True)
    (DATA_DIR / "logs").mkdir(exist_ok=True)
    con = sqlite3.connect(DATA_DIR / "reports.db")
    con.row_factory = sqlite3.Row
    con.execute("""CREATE TABLE IF NOT EXISTS reports (
        id TEXT PRIMARY KEY, at INTEGER, kind TEXT, mod TEXT, name TEXT, version TEXT, list TEXT, game TEXT,
        patcher TEXT, text TEXT, logs INTEGER, who TEXT, status TEXT DEFAULT 'new',
        claude_note TEXT DEFAULT '', my_note TEXT DEFAULT '', pulled INTEGER)""")
    have = {r[1] for r in con.execute("PRAGMA table_info(reports)")}
    for col, decl in (("subject", "TEXT DEFAULT ''"), ("reply", "TEXT DEFAULT ''"), ("synced", "INTEGER DEFAULT 1")):
        if col not in have:
            con.execute(f"ALTER TABLE reports ADD COLUMN {col} {decl}")
    return con


def reports(status=None, kind=None):
    q, args = "SELECT * FROM reports", []
    where = []
    if status:
        where.append("status = ?"); args.append(status)
    if kind:
        where.append("kind = ?"); args.append(kind)
    if where:
        q += " WHERE " + " AND ".join(where)
    with db() as con:
        return [dict(r) for r in con.execute(q + " ORDER BY at DESC", args)]


def report(rid):
    """one report by id, or by the start of its id"""
    with db() as con:
        rows = [dict(r) for r in con.execute("SELECT * FROM reports WHERE id LIKE ?", (rid.lower() + "%",))]
    if len(rows) != 1:
        raise KeyError(f"{'no report' if not rows else 'more than one report'} starts with {rid}")
    return rows[0]


def set_field(rid, field, value):
    """status and reply are what the player sees in My reports: they're marked for sending to the inbox (sync)"""
    if field not in ("status", "reply", "claude_note", "my_note"):
        raise ValueError(field)
    if field == "status" and value not in STATUSES:
        raise ValueError(f"status is one of {', '.join(STATUSES)}")
    r = report(rid)
    with db() as con:
        con.execute(f"UPDATE reports SET {field} = ?{', synced = 0' if field in ('status', 'reply') else ''} WHERE id = ?", (value, r["id"]))


def unsynced():
    with db() as con:
        return con.execute("SELECT COUNT(*) FROM reports WHERE synced = 0").fetchone()[0]


def sync(c=None):
    """sends changed statuses and replies to the inbox, where the player's My reports shows them; returns how many"""
    c = c or load_config()
    with db() as con:
        rows = [dict(r) for r in con.execute("SELECT id, status, reply FROM reports WHERE synced = 0")]
    sent = 0
    for r in rows:
        try:
            _inbox(c, "POST", f"/v1/admin/reports/{r['id']}", body={"status": r["status"], "reply": r["reply"] or ""})
            sent += 1
        except Gone:
            pass                                   # expired from the inbox: nothing left to update there
        with db() as con:
            con.execute("UPDATE reports SET synced = 1 WHERE id = ?", (r["id"],))
    return sent


def delete_report(c, rid):
    """removes a report from the inbox (the player's list too) and from here: for spam"""
    r = report(rid)
    try:
        _inbox(c, "DELETE", f"/v1/admin/reports/{r['id']}")
    except Gone:
        pass
    logs_path(r).unlink(missing_ok=True)
    with db() as con:
        con.execute("DELETE FROM reports WHERE id = ?", (r["id"],))


def same_install(r):
    """how many reports came from the same patcher install (a hint for spam)"""
    with db() as con:
        return con.execute("SELECT COUNT(*) FROM reports WHERE who = ?", (r["who"],)).fetchone()[0]


def logs_path(r):
    return DATA_DIR / "logs" / (r["id"] + ".zip")


def log_files(r):
    """names of the files in a report's logs zip"""
    p = logs_path(r)
    if not p.is_file():
        return []
    try:
        with zipfile.ZipFile(p) as z:
            return [i.filename for i in z.infolist() if not i.is_dir() and i.file_size < 64 << 20]
    except zipfile.BadZipFile:
        return []


def log_text(r, name):
    with zipfile.ZipFile(logs_path(r)) as z:
        info = z.getinfo(name)
        if info.file_size > 64 << 20:
            return "(too big to show)"
        return z.read(info).decode("utf-8", "replace")


# ------------------------------------------------------------------ the inbox
class Gone(RuntimeError):
    """the inbox no longer has that report (it expired or was deleted)"""


def _inbox(c, method, path, want_bytes=False, body=None):
    if not (c["inbox"].startswith("https://") or c["inbox"].startswith("http://127.0.0.1:")) or not c["token"]:
        raise RuntimeError("Set the inbox address and token in Settings first.")
    headers = {"Authorization": "Bearer " + c["token"], "User-Agent": UA}
    data = None
    if body is not None:
        data = json.dumps(body).encode("utf-8")
        headers["Content-Type"] = "application/json"
    req = urllib.request.Request(c["inbox"].rstrip("/") + path, method=method, data=data, headers=headers)
    try:
        with urllib.request.urlopen(req, timeout=60) as r:
            data = r.read(64 << 20)
    except urllib.error.HTTPError as e:
        if e.code == 404 and "/v1/admin/reports/" in path:
            raise Gone(f"the inbox no longer has {path.split('/')[4]}")
        raise RuntimeError(f"The inbox said HTTP {e.code} for {path}" + (": wrong token?" if e.code == 401 else ""))
    except (urllib.error.URLError, OSError) as e:
        raise RuntimeError(f"Can't reach the inbox at {c['inbox']}: {getattr(e, 'reason', e)}")
    return data if want_bytes else json.loads(data)


def pull(c=None):
    """downloads new reports and their logs (the inbox then deletes the logs but keeps the report, so the player can
    follow it), and sends changed statuses and replies; returns how many reports came in"""
    c = c or load_config()
    got = 0
    for r in _inbox(c, "GET", "/v1/admin/reports?fresh=1")["reports"]:
        rid = str(r.get("id", ""))
        if not re.fullmatch(r"[0-9a-f-]{36}", rid):
            continue
        with db() as con:
            have = con.execute("SELECT 1 FROM reports WHERE id = ?", (rid,)).fetchone()
        if not have:
            if int(r.get("logs") or 0) > 0:
                try:
                    data = _inbox(c, "GET", f"/v1/admin/reports/{rid}/logs", want_bytes=True)
                    if data[:2] == b"PK":
                        (DATA_DIR / "logs" / (rid + ".zip")).write_bytes(data)
                except RuntimeError:
                    pass                           # keep the report without its logs
            with db() as con:
                con.execute("INSERT INTO reports (id, at, kind, mod, name, version, list, game, patcher, subject, text, logs, who, pulled) "
                            "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                            (rid, int(r.get("at") or 0), str(r.get("kind", "")), str(r.get("mod", "")), str(r.get("name", "")),
                             str(r.get("version", "")), str(r.get("list", "")), str(r.get("game", "")), str(r.get("patcher", "")),
                             str(r.get("subject", "")), str(r.get("text", "")), int(r.get("logs") or 0), str(r.get("who", "")),
                             int(datetime.datetime.now().timestamp() * 1000)))
            got += 1
        _inbox(c, "POST", f"/v1/admin/reports/{rid}/pulled")
    sync(c)
    return got


# ------------------------------------------------------------------ ratings (quest-ratings.json)
def ratings_path(c):
    return Path(c["mods_repo"]).expanduser() / "quest-ratings.json"


def load_ratings(c):
    return json.loads(ratings_path(c).read_text(encoding="utf-8"))


def save_ratings(c, data):
    data["updated"] = datetime.date.today().isoformat()
    text = json.dumps(data, indent=2, ensure_ascii=False) + "\n"
    json.loads(text)
    ratings_path(c).write_text(text, encoding="utf-8")


def set_rating(c, key, rating, version, game, tested, why):
    if rating not in RATINGS:
        raise ValueError("rating is " + ", ".join(RATINGS))
    if not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9._-]{0,63}:[A-Za-z0-9][A-Za-z0-9._-]{0,127}", key):
        raise ValueError("the mod is <list>:<id>, like retubed:retubed.mods.nointros")
    if not why.strip():
        raise ValueError("say why: players read it on the mod's page")
    data = load_ratings(c)
    data.setdefault("mods", {})[key] = {"rating": rating, "version": version.strip(), "game": game.strip(),
                                        "tested": tested.strip(), "why": why.strip()}
    save_ratings(c, data)


def remove_rating(c, key):
    data = load_ratings(c)
    if data.get("mods", {}).pop(key, None) is not None:
        save_ratings(c, data)


def set_reports_address(c, url):
    data = load_ratings(c)
    if url:
        data["reports"] = url.rstrip("/")
    else:
        data.pop("reports", None)
    save_ratings(c, data)


def known_mods(c):
    """{"<list>:<id>": (name, newest version, game)} from Condiment-Mods' index.json and RETUBED-Mods' index"""
    mods = {}
    try:
        for m in json.loads((Path(c["mods_repo"]).expanduser() / "index.json").read_text(encoding="utf-8"))["mods"]:
            mods["condiment:" + m["id"]] = (m.get("name", m["id"]), m.get("version", ""), m.get("game", ""))
    except (OSError, ValueError, KeyError):
        pass
    cache = DATA_DIR / "retubed-index.json"
    try:
        req = urllib.request.Request(RETUBED_INDEX, headers={"User-Agent": UA})
        with urllib.request.urlopen(req, timeout=20) as r:
            text = r.read(8 << 20).decode("utf-8")
        json.loads(text)
        DATA_DIR.mkdir(parents=True, exist_ok=True)
        cache.write_text(text, encoding="utf-8")
    except Exception:
        text = cache.read_text(encoding="utf-8") if cache.is_file() else '{"mods": []}'
    try:
        for m in json.loads(text)["mods"]:
            v = (m.get("versions") or [{}])[0]
            mods["retubed:" + m["id"]] = (m.get("name", m["id"]), v.get("version", ""), "")
    except (ValueError, KeyError, TypeError):
        pass
    return mods


# ------------------------------------------------------------------ git
def git(c, *args, check=True):
    p = subprocess.run(["git", "-C", str(Path(c["mods_repo"]).expanduser()), *args], capture_output=True, text=True)
    if check and p.returncode:
        raise RuntimeError(f"git {' '.join(args)}:\n{p.stdout}{p.stderr}")
    return p.stdout


def ratings_diff(c):
    return git(c, "diff", "--", "quest-ratings.json")


def private_hits(c, text):
    """lines of the private-strings file that appear in text (they must never be published)"""
    p = Path(c.get("private_strings", "")).expanduser()
    if not p.is_file():
        return []
    words = [w.strip() for w in p.read_text(encoding="utf-8", errors="replace").splitlines() if w.strip()]
    low = text.lower()
    return [w for w in words if w.lower() in low]


def push_ratings(c, message):
    """commits quest-ratings.json and pushes it; returns git's output"""
    if not ratings_diff(c).strip():
        raise RuntimeError("Nothing to push: quest-ratings.json has no changes.")
    if private_hits(c, ratings_diff(c)):
        raise RuntimeError("The changes contain one of your private strings: not pushed.")
    out = git(c, "pull", "--rebase", "--autostash")
    git(c, "add", "quest-ratings.json")
    git(c, "-c", f"user.name={c['git_name']}", "-c", f"user.email={c['git_email']}", "commit", "-m", message.strip() or "Update Quest ratings")
    out += git(c, "-c", "credential.helper=", "-c", "credential.helper=!gh auth git-credential", "push")
    return out + git(c, "log", "--oneline", "-1")


# ------------------------------------------------------------------ pull requests (gh)
def gh(c, *args):
    p = subprocess.run(["gh", *args, "-R", c["github"]], capture_output=True, text=True)
    if p.returncode:
        raise RuntimeError(f"gh {' '.join(args)}:\n{p.stdout}{p.stderr}")
    return p.stdout


def pull_requests(c):
    return json.loads(gh(c, "pr", "list", "--state", "open", "--limit", "100", "--json",
                         "number,title,author,createdAt,url,body,additions,deletions,changedFiles,headRefName,isDraft,mergeable"))


def pr_files(c, n):
    return json.loads(gh(c, "pr", "view", str(int(n)), "--json", "files"))["files"]


def pr_diff(c, n):
    return gh(c, "pr", "diff", str(int(n)))


def pr_checks(c, n):
    p = subprocess.run(["gh", "pr", "checks", str(int(n)), "-R", c["github"]], capture_output=True, text=True)
    return (p.stdout + p.stderr).strip() or "No checks."


def file_flag(path):
    """why a changed file needs a closer look, or ''"""
    if path.startswith(".github/"):
        return "changes a GitHub workflow: it could run code with the repo's permissions"
    if path.startswith("scripts/"):
        return "changes the list's own scripts"
    if path in ("index.json", "quest-ratings.json"):
        return "built or set by you, not by mod authors"
    if not path.startswith("mods/"):
        return "outside mods/"
    if re.search(r"\.(dll|so|zip|qmod)$", path, re.I):
        return "mod code: only from authors you trust"
    return ""


def merge_pr(c, n):
    out = gh(c, "pr", "merge", str(int(n)), "--squash")
    try:
        out += git(c, "pull", "--rebase", "--autostash")
    except RuntimeError as e:
        out += f"\n(merged, but updating your local copy failed: {e})"
    return out


def close_pr(c, n, comment):
    return gh(c, "pr", "close", str(int(n)), *(["--comment", comment] if comment.strip() else []))


def comment_pr(c, n, comment):
    return gh(c, "pr", "comment", str(int(n)), "--body", comment)


def when(ms):
    return datetime.datetime.fromtimestamp((ms or 0) / 1000).strftime("%Y-%m-%d %H:%M")

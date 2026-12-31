"""Condiment Review: the Qt6 desktop app. Reports from players, Quest ratings, and pull requests to Condiment-Mods.

Run: ./condiment-review   (no arguments)
"""
import datetime
import re
import sys
import traceback
import webbrowser

from PyQt6.QtCore import QDate, QObject, QRunnable, Qt, QThreadPool, pyqtSignal
from PyQt6.QtGui import QAction, QColor, QFont, QFontDatabase, QIcon, QTextCharFormat, QTextCursor, QTextDocument
from PyQt6.QtWidgets import (QAbstractItemView, QApplication, QCheckBox, QComboBox, QCompleter, QDateEdit, QDialog,
                             QDialogButtonBox, QFormLayout, QGroupBox, QHBoxLayout, QHeaderView, QInputDialog, QLabel,
                             QLineEdit, QMainWindow, QMessageBox, QPlainTextEdit, QPushButton, QSplitter, QTableWidget,
                             QTableWidgetItem, QTabWidget, QVBoxLayout, QWidget)

import core

KIND_COLORS = {"broken": QColor(232, 120, 80), "malicious": QColor(230, 70, 70), "other": QColor(140, 150, 170)}
STATUS_COLORS = {"new": QColor(90, 170, 255), "looking": QColor(240, 190, 70), "resolved": QColor(96, 200, 120), "dismissed": QColor(130, 130, 130)}


# ------------------------------------------------------------------ background work
class _Signals(QObject):
    done = pyqtSignal(object)
    failed = pyqtSignal(str)


class Job(QRunnable):
    """runs fn() off the UI thread, then done(result) or failed(message) on it"""
    live = set()

    def __init__(self, fn, done, failed):
        super().__init__()
        self.fn, self.s = fn, _Signals()
        self.s.done.connect(done)
        self.s.failed.connect(failed)
        Job.live.add(self)

    def run(self):
        try:
            self.s.done.emit(self.fn())
        except Exception as e:
            traceback.print_exc()
            self.s.failed.emit(str(e))
        finally:
            Job.live.discard(self)


def mono():
    f = QFontDatabase.systemFont(QFontDatabase.SystemFont.FixedFont)
    f.setPointSize(max(9, f.pointSize()))
    return f


def plain(read_only=True, mono_font=False):
    t = QPlainTextEdit()
    t.setReadOnly(read_only)
    if mono_font:
        t.setFont(mono())
        t.setLineWrapMode(QPlainTextEdit.LineWrapMode.NoWrap)
    return t


def item(text, color=None):
    i = QTableWidgetItem(str(text))
    i.setFlags(i.flags() & ~Qt.ItemFlag.ItemIsEditable)
    if color is not None:
        i.setForeground(color)
    return i


def table(headers):
    t = QTableWidget(0, len(headers))
    t.setHorizontalHeaderLabels(headers)
    t.setSelectionBehavior(QAbstractItemView.SelectionBehavior.SelectRows)
    t.setSelectionMode(QAbstractItemView.SelectionMode.SingleSelection)
    t.verticalHeader().setVisible(False)
    t.horizontalHeader().setSectionResizeMode(QHeaderView.ResizeMode.ResizeToContents)
    t.horizontalHeader().setStretchLastSection(True)
    t.setAlternatingRowColors(True)
    return t


class Base(QWidget):
    def __init__(self, win):
        super().__init__()
        self.win = win

    def run(self, fn, done, what):
        self.win.status(what + "...")
        def ok(r):
            self.win.status("")
            done(r)
        def bad(msg):
            self.win.status("")
            QMessageBox.warning(self, "Condiment Review", f"{what} failed:\n\n{msg}")
        QThreadPool.globalInstance().start(Job(fn, ok, bad))


# ------------------------------------------------------------------ Reports
class ReportsTab(Base):
    def __init__(self, win):
        super().__init__(win)
        self.cur = None
        top = QHBoxLayout()
        self.get = QPushButton("Get new reports")
        self.get.clicked.connect(self.pull)
        self.status_filter = QComboBox()
        self.status_filter.addItem("Open (New + Looking into it)", "open")
        self.status_filter.addItem("All", "")
        for s in core.STATUSES:
            self.status_filter.addItem(core.STATUS_NAMES[s], s)
        self.kind_filter = QComboBox()
        self.kind_filter.addItem("All kinds", "")
        for k, n in core.KIND_NAMES.items():
            self.kind_filter.addItem(n, k)
        self.status_filter.currentIndexChanged.connect(self.refresh)
        self.kind_filter.currentIndexChanged.connect(self.refresh)
        self.count = QLabel()
        top.addWidget(self.get)
        top.addWidget(QLabel("Show:"))
        top.addWidget(self.status_filter)
        top.addWidget(self.kind_filter)
        top.addStretch(1)
        top.addWidget(self.count)

        self.list = table(["Received", "Kind", "Subject", "Mod", "Status", "Logs"])
        self.list.itemSelectionChanged.connect(self.pick)

        # the report
        self.head = QLabel()
        self.head.setTextFormat(Qt.TextFormat.PlainText)
        self.head.setWordWrap(True)
        self.head.setTextInteractionFlags(Qt.TextInteractionFlag.TextSelectableByMouse)
        self.said = plain()
        self.said.setMaximumHeight(130)
        status_row = QHBoxLayout()
        self.status_buttons = {}
        for s in core.STATUSES:
            b = QPushButton(core.STATUS_NAMES[s])
            b.setCheckable(True)
            b.clicked.connect(lambda _, s=s: self.set_status(s))
            self.status_buttons[s] = b
            status_row.addWidget(b)
        status_row.addStretch(1)
        self.rate = QPushButton("Rate this mod...")
        self.rate.clicked.connect(self.rate_mod)
        status_row.addWidget(self.rate)
        self.delete = QPushButton("Delete (spam)")
        self.delete.clicked.connect(self.delete_report)
        status_row.addWidget(self.delete)

        # the reply the player sees in My reports
        reply_box = QGroupBox("Reply to the player (shown in their My reports, with the status)")
        rpl = QVBoxLayout(reply_box)
        self.reply = plain(read_only=False)
        self.reply.setMaximumHeight(80)
        self.reply.setPlaceholderText("Optional. e.g. Thanks: fixed in the next compat layer release.")
        rrow = QHBoxLayout()
        self.sync_state = QLabel()
        send_reply = QPushButton("Save and send reply")
        send_reply.clicked.connect(self.save_reply)
        rrow.addWidget(self.sync_state, 1)
        rrow.addWidget(send_reply)
        rpl.addWidget(self.reply)
        rpl.addLayout(rrow)
        self.reply_box = reply_box

        # logs
        logs_box = QGroupBox("Logs")
        lv = QVBoxLayout(logs_box)
        lrow = QHBoxLayout()
        self.log_pick = QComboBox()
        self.log_pick.currentIndexChanged.connect(self.show_log)
        self.errors_only = QCheckBox("Errors and warnings only")
        self.errors_only.toggled.connect(self.show_log)
        self.find = QLineEdit()
        self.find.setPlaceholderText("Find in log (Enter for next)")
        self.find.returnPressed.connect(self.find_next)
        lrow.addWidget(self.log_pick, 1)
        lrow.addWidget(self.errors_only)
        lrow.addWidget(self.find, 1)
        self.log = plain(mono_font=True)
        lv.addLayout(lrow)
        lv.addWidget(self.log)

        # notes
        notes = QGroupBox("Notes")
        nv = QVBoxLayout(notes)
        nv.addWidget(QLabel("Claude's notes (added when you ask Claude to look at reports):"))
        self.claude = plain()
        self.claude.setMaximumHeight(110)
        nv.addWidget(self.claude)
        nv.addWidget(QLabel("Your notes:"))
        self.mine = plain(read_only=False)
        self.mine.setMaximumHeight(90)
        nv.addWidget(self.mine)
        save = QPushButton("Save your notes")
        save.clicked.connect(self.save_note)
        nv.addWidget(save, alignment=Qt.AlignmentFlag.AlignRight)

        right = QWidget()
        rv = QVBoxLayout(right)
        rv.addWidget(self.head)
        rv.addWidget(QLabel("What the player wrote:"))
        rv.addWidget(self.said)
        rv.addLayout(status_row)
        rv.addWidget(reply_box)
        split2 = QSplitter(Qt.Orientation.Vertical)
        split2.addWidget(logs_box)
        split2.addWidget(notes)
        split2.setStretchFactor(0, 3)
        rv.addWidget(split2, 1)

        split = QSplitter()
        split.addWidget(self.list)
        split.addWidget(right)
        split.setStretchFactor(1, 2)
        split.setSizes([480, 900])
        v = QVBoxLayout(self)
        v.addLayout(top)
        v.addWidget(split, 1)
        self.show_report(None)
        self.refresh()

    def pull(self):
        self.get.setEnabled(False)
        def done(n):
            self.get.setEnabled(True)
            left = core.unsynced()
            self.win.status((f"{n} new report(s)." if n else "No new reports.") + (f" {left} status change(s) not sent yet." if left else ""), 6000)
            self.refresh()
        def bad(msg):
            self.get.setEnabled(True)
            QMessageBox.warning(self, "Condiment Review", "Getting reports failed:\n\n" + msg)
        self.win.status("Getting new reports...")
        QThreadPool.globalInstance().start(Job(lambda: core.pull(core.load_config()), done, bad))

    def refresh(self):
        keep = self.cur["id"] if self.cur else None
        st, kind = self.status_filter.currentData(), self.kind_filter.currentData()
        rows = core.reports(None if st in ("", "open") else st, kind or None)
        if st == "open":
            rows = [r for r in rows if r["status"] in ("new", "looking")]
        self.rows = rows
        self.list.blockSignals(True)
        self.list.setRowCount(len(rows))
        pick = -1
        for i, r in enumerate(rows):
            mod = ((r["name"] or r["mod"]) + " " + (r["version"] or "")).strip()
            self.list.setItem(i, 0, item(core.when(r["at"])))
            self.list.setItem(i, 1, item(core.KIND_NAMES.get(r["kind"], r["kind"]), KIND_COLORS.get(r["kind"])))
            self.list.setItem(i, 2, item(r.get("subject") or r["text"][:60]))
            self.list.setItem(i, 3, item(mod or "-"))
            self.list.setItem(i, 4, item(core.STATUS_NAMES.get(r["status"], r["status"]), STATUS_COLORS.get(r["status"])))
            self.list.setItem(i, 5, item("yes" if r["logs"] else ""))
            if r["id"] == keep:
                pick = i
        self.list.blockSignals(False)
        new = len(core.reports("new"))
        self.count.setText(f"{len(rows)} shown, {new} new")
        self.win.set_badge(new)
        if pick >= 0:
            self.list.selectRow(pick)
        else:
            self.show_report(None)

    def pick(self):
        i = self.list.currentRow()
        self.show_report(self.rows[i] if 0 <= i < len(self.rows) else None)

    def show_report(self, r):
        self.cur = r
        on = r is not None
        for w in (self.said, self.claude, self.mine, self.rate, self.delete, self.reply_box, self.log_pick, self.find, self.errors_only, *self.status_buttons.values()):
            w.setEnabled(on)
        if not on:
            self.head.setText("Pick a report on the left.")
            for w in (self.said, self.claude, self.mine, self.log, self.reply):
                w.setPlainText("")
            self.log_pick.clear()
            return
        others = core.same_install(r) - 1
        about = (f"{r['name'] or r['mod']} {r['version']}\nMod {r['mod']}   ·   from list {r['list'] or '?'}\n" if r["mod"]
                 else "sent from Report a problem\n")
        self.head.setText(
            f"{r.get('subject') or '(no subject)'}\n{core.KIND_NAMES.get(r['kind'], r['kind'])}: {about}"
            f"Received {core.when(r['at'])}   ·   game {r['game'] or '?'}   ·   patcher {r['patcher'] or '?'}   ·   report {r['id'][:8]}"
            + (f"\nThis player has sent {others} other report(s)." if others > 0 else ""))
        self.said.setPlainText(r["text"])
        self.claude.setPlainText(r["claude_note"] or "")
        self.mine.setPlainText(r["my_note"] or "")
        self.reply.setPlainText(r.get("reply") or "")
        self.rate.setEnabled(bool(r["mod"]))
        self.sync_state.setText("Not sent to the player yet." if r.get("synced") == 0 else "The player sees this status and reply.")
        for s, b in self.status_buttons.items():
            b.setChecked(s == r["status"])
        self.log_pick.blockSignals(True)
        self.log_pick.clear()
        files = core.log_files(r)
        for f in files:
            self.log_pick.addItem(f)
        self.log_pick.blockSignals(False)
        if not files:
            self.log.setPlainText("No logs attached." if not r["logs"] else "The logs couldn't be downloaded.")
        else:
            pref = next((i for i, f in enumerate(files) if f.endswith("LogOutput.log") and f.startswith("last-run")), 0)
            self.log_pick.setCurrentIndex(pref)
            self.show_log()

    def show_log(self):
        if not self.cur or self.log_pick.count() == 0:
            return
        try:
            text = core.log_text(self.cur, self.log_pick.currentText())
        except Exception as e:
            text = f"(can't read it: {e})"
        if self.errors_only.isChecked():
            text = "\n".join(l for l in text.splitlines() if re.search(r"error|exception|warn|fatal|crash|fail", l, re.I)) or "(no errors or warnings)"
        self.log.setPlainText(text)

    def find_next(self):
        q = self.find.text()
        if q and not self.log.find(q):
            self.log.moveCursor(QTextCursor.MoveOperation.Start)
            if not self.log.find(q):
                self.win.status(f"'{q}' isn't in this log.", 4000)

    def set_status(self, s):
        if self.cur:
            core.set_field(self.cur["id"], "status", s)
            self.refresh()
            self.send()

    def save_reply(self):
        if self.cur:
            core.set_field(self.cur["id"], "reply", self.reply.toPlainText().strip())
            self.refresh()
            self.send()

    def send(self):
        """status and reply go to the inbox, for the player's My reports"""
        def done(n):
            self.win.status("Sent to the player's My reports.", 4000)
            self.refresh()
        def bad(msg):
            self.win.status("Couldn't reach the inbox; it'll be sent with the next Get new reports.", 8000)
            self.refresh()
        QThreadPool.globalInstance().start(Job(lambda: core.sync(core.load_config()), done, bad))

    def delete_report(self):
        r = self.cur
        if r and QMessageBox.question(self, "Delete report", f"Delete \"{r.get('subject') or r['id'][:8]}\" from the inbox and from here? "
                                      "The player's My reports loses it too. Use this for spam.") == QMessageBox.StandardButton.Yes:
            self.run(lambda: core.delete_report(core.load_config(), r["id"]), lambda _: (self.show_report(None), self.refresh()), "Deleting")

    def save_note(self):
        if self.cur:
            core.set_field(self.cur["id"], "my_note", self.mine.toPlainText())
            self.win.status("Notes saved.", 3000)
            self.refresh()

    def rate_mod(self):
        if self.cur:
            self.win.ratings.prefill(self.cur["mod"], self.cur["version"], self.cur["game"])
            self.win.tabs.setCurrentWidget(self.win.ratings)


# ------------------------------------------------------------------ Ratings
class RatingsTab(Base):
    def __init__(self, win):
        super().__init__(win)
        self.known = {}
        self.list = table(["Mod", "Rating", "Version", "Game", "Tested"])
        self.list.itemSelectionChanged.connect(self.pick)
        self.filter = QLineEdit()
        self.filter.setPlaceholderText("Filter")
        self.filter.textChanged.connect(self.refresh)

        form = QFormLayout()
        self.key = QComboBox()
        self.key.setEditable(True)
        self.key.setInsertPolicy(QComboBox.InsertPolicy.NoInsert)
        self.key.currentTextChanged.connect(self.key_changed)
        self.key_name = QLabel()
        self.rating = QComboBox()
        self.rating.addItem("Functional", "functional")
        self.rating.addItem("Borked", "borked")
        self.rating.addItem("Not tested (with a note)", "not tested")
        self.version = QLineEdit()
        self.game = QLineEdit()
        self.tested = QDateEdit(QDate.currentDate())
        self.tested.setCalendarPopup(True)
        self.tested.setDisplayFormat("yyyy-MM-dd")
        self.why = plain(read_only=False)
        self.why.setPlaceholderText("What works or doesn't, and why. Players read this on the mod's page.")
        form.addRow("Mod (<list>:<id>)", self.key)
        form.addRow("", self.key_name)
        form.addRow("Rating", self.rating)
        form.addRow("Tested version", self.version)
        form.addRow("Game build", self.game)
        form.addRow("Tested on", self.tested)
        form.addRow("Why", self.why)
        brow = QHBoxLayout()
        for text, fn in (("New", self.new), ("Save rating", self.save), ("Remove rating", self.remove)):
            b = QPushButton(text)
            b.clicked.connect(fn)
            brow.addWidget(b)
        brow.addStretch(1)

        push_box = QGroupBox("Publish")
        pv = QVBoxLayout(push_box)
        self.changes = QLabel()
        self.message = QLineEdit()
        self.message.setPlaceholderText("What changed (commit message)")
        prow = QHBoxLayout()
        show = QPushButton("Show changes")
        show.clicked.connect(self.show_diff)
        self.push = QPushButton("Push to GitHub")
        self.push.clicked.connect(self.do_push)
        prow.addWidget(self.changes, 1)
        prow.addWidget(show)
        prow.addWidget(self.push)
        pv.addWidget(self.message)
        pv.addLayout(prow)

        right = QWidget()
        rv = QVBoxLayout(right)
        rv.addLayout(form)
        rv.addLayout(brow)
        rv.addStretch(1)
        rv.addWidget(push_box)
        left = QWidget()
        lv = QVBoxLayout(left)
        lv.setContentsMargins(0, 0, 0, 0)
        lv.addWidget(self.filter)
        lv.addWidget(self.list)
        split = QSplitter()
        split.addWidget(left)
        split.addWidget(right)
        split.setSizes([620, 700])
        QVBoxLayout(self).addWidget(split)
        self.refresh()
        self.run(lambda: core.known_mods(core.load_config()), self.got_known, "Loading the mod lists")

    def got_known(self, known):
        self.known = known
        cur = self.key.currentText()
        self.key.blockSignals(True)
        self.key.clear()
        self.key.addItems(sorted(known))
        self.key.setEditText(cur)
        self.key.blockSignals(False)
        c = QCompleter(sorted(known))
        c.setCaseSensitivity(Qt.CaseSensitivity.CaseInsensitive)
        c.setFilterMode(Qt.MatchFlag.MatchContains)
        self.key.setCompleter(c)
        self.key_changed(cur)

    def key_changed(self, key):
        k = self.known.get(key)
        self.key_name.setText(f"{k[0]}  ·  newest version {k[1] or '?'}" if k else ("not in the Condiment or RETUBED lists" if key else ""))

    def data(self):
        try:
            return core.load_ratings(core.load_config())
        except Exception as e:
            self.win.status(f"Can't read quest-ratings.json: {e}", 8000)
            return {"mods": {}}

    def refresh(self):
        mods = self.data().get("mods", {})
        f = self.filter.text().lower()
        self.keys = [k for k in mods if f in k.lower() or f in mods[k].get("why", "").lower()]
        self.list.blockSignals(True)
        self.list.setRowCount(len(self.keys))
        for i, k in enumerate(self.keys):
            m = mods[k]
            r = m.get("rating", "")
            self.list.setItem(i, 0, item(k))
            self.list.setItem(i, 1, item(r.capitalize(), {"functional": QColor(96, 200, 120), "borked": QColor(232, 92, 80)}.get(r, QColor(140, 150, 170))))
            self.list.setItem(i, 2, item(m.get("version", "")))
            self.list.setItem(i, 3, item(m.get("game", "")))
            self.list.setItem(i, 4, item(m.get("tested", "")))
        self.list.blockSignals(False)
        try:
            n = len([l for l in core.ratings_diff(core.load_config()).splitlines() if l[:1] in "+-" and l[:3] not in ("+++", "---")])
            self.changes.setText(f"{n} changed line(s) not pushed yet." if n else "Everything is pushed.")
            self.push.setEnabled(n > 0)
        except Exception as e:
            self.changes.setText(f"(git: {e})")
            self.push.setEnabled(False)

    def pick(self):
        i = self.list.currentRow()
        if not 0 <= i < len(self.keys):
            return
        k = self.keys[i]
        m = self.data()["mods"].get(k, {})
        self.key.setEditText(k)
        self.rating.setCurrentIndex(max(0, self.rating.findData(m.get("rating", "functional"))))
        self.version.setText(m.get("version", ""))
        self.game.setText(m.get("game", ""))
        d = QDate.fromString(m.get("tested", ""), "yyyy-MM-dd")
        self.tested.setDate(d if d.isValid() else QDate.currentDate())
        self.why.setPlainText(m.get("why", ""))

    def new(self):
        self.list.clearSelection()
        self.key.setEditText("")
        self.version.clear()
        self.game.clear()
        self.tested.setDate(QDate.currentDate())
        self.why.clear()

    def prefill(self, key, version, game):
        existing = self.data()["mods"].get(key)
        if existing and key in self.keys:
            self.list.selectRow(self.keys.index(key))
        else:
            self.new()
            self.key.setEditText(key)
        self.version.setText(version)
        if game:
            self.game.setText(game)
        self.tested.setDate(QDate.currentDate())

    def save(self):
        try:
            core.set_rating(core.load_config(), self.key.currentText().strip(), self.rating.currentData(), self.version.text(),
                            self.game.text(), self.tested.date().toString("yyyy-MM-dd"), self.why.toPlainText())
        except Exception as e:
            QMessageBox.warning(self, "Condiment Review", str(e))
            return
        self.win.status("Saved to quest-ratings.json (not pushed yet).", 5000)
        self.refresh()

    def remove(self):
        k = self.key.currentText().strip()
        if k and QMessageBox.question(self, "Remove rating", f"Remove the rating for {k}? It goes back to Not Tested.") == QMessageBox.StandardButton.Yes:
            core.remove_rating(core.load_config(), k)
            self.new()
            self.refresh()

    def show_diff(self):
        try:
            d = core.ratings_diff(core.load_config())
        except Exception as e:
            d = str(e)
        TextDialog(self, "Changes to quest-ratings.json", d or "No changes.").exec()

    def do_push(self):
        c = core.load_config()
        d = core.ratings_diff(c)
        if core.private_hits(c, d):
            QMessageBox.critical(self, "Not pushed", "The changes contain one of your private strings. Take it out first.")
            return
        dlg = TextDialog(self, "Push these changes to GitHub?", d, ok="Push")
        if dlg.exec() != QDialog.DialogCode.Accepted:
            return
        msg = self.message.text().strip() or "Update Quest ratings"
        def done(out):
            self.message.clear()
            self.refresh()
            self.win.status("Pushed. Patchers pick it up on their next refresh.", 8000)
        self.run(lambda: core.push_ratings(c, msg), done, "Pushing")


# ------------------------------------------------------------------ Pull requests
class PullsTab(Base):
    def __init__(self, win):
        super().__init__(win)
        self.prs, self.cur = [], None
        top = QHBoxLayout()
        b = QPushButton("Refresh")
        b.clicked.connect(self.refresh)
        top.addWidget(b)
        top.addStretch(1)
        self.count = QLabel()
        top.addWidget(self.count)
        self.list = table(["#", "Title", "Author", "Opened", "Changes"])
        self.list.itemSelectionChanged.connect(self.pick)
        self.head = QLabel()
        self.head.setTextFormat(Qt.TextFormat.PlainText)
        self.head.setWordWrap(True)
        self.body = plain()
        self.body.setMaximumHeight(120)
        self.files = table(["File", "+", "-", "Look closer"])
        self.files.setMaximumHeight(170)
        self.diff = plain(mono_font=True)
        self.checks = QLabel()
        self.checks.setTextFormat(Qt.TextFormat.PlainText)
        self.checks.setWordWrap(True)
        brow = QHBoxLayout()
        self.buttons = []
        for text, fn in (("Merge (squash)", self.merge), ("Comment...", self.comment), ("Close...", self.close_pr), ("Open on GitHub", self.browse)):
            x = QPushButton(text)
            x.clicked.connect(fn)
            brow.addWidget(x)
            self.buttons.append(x)
        brow.addStretch(1)
        right = QWidget()
        rv = QVBoxLayout(right)
        rv.addWidget(self.head)
        rv.addWidget(self.body)
        rv.addWidget(QLabel("Files:"))
        rv.addWidget(self.files)
        rv.addWidget(self.checks)
        rv.addWidget(self.diff, 1)
        rv.addLayout(brow)
        split = QSplitter()
        split.addWidget(self.list)
        split.addWidget(right)
        split.setSizes([480, 900])
        v = QVBoxLayout(self)
        v.addLayout(top)
        v.addWidget(split, 1)
        self.show_pr(None)

    def refresh(self):
        def done(prs):
            self.prs = prs
            self.list.setRowCount(len(prs))
            for i, p in enumerate(prs):
                self.list.setItem(i, 0, item(p["number"]))
                self.list.setItem(i, 1, item(("[draft] " if p.get("isDraft") else "") + p["title"]))
                self.list.setItem(i, 2, item((p.get("author") or {}).get("login", "?")))
                self.list.setItem(i, 3, item(p.get("createdAt", "")[:10]))
                self.list.setItem(i, 4, item(f"+{p.get('additions', 0)} -{p.get('deletions', 0)}, {p.get('changedFiles', 0)} file(s)"))
            self.count.setText(f"{len(prs)} open")
            self.show_pr(None)
        self.run(lambda: core.pull_requests(core.load_config()), done, "Loading pull requests")

    def pick(self):
        i = self.list.currentRow()
        if not 0 <= i < len(self.prs):
            return
        p = self.prs[i]
        self.show_pr(p)
        c = core.load_config()
        n = p["number"]
        def got(r):
            files, diff, checks = r
            if self.cur is not p:
                return
            self.files.setRowCount(len(files))
            for j, f in enumerate(files):
                flag = core.file_flag(f["path"])
                self.files.setItem(j, 0, item(f["path"]))
                self.files.setItem(j, 1, item(f.get("additions", 0)))
                self.files.setItem(j, 2, item(f.get("deletions", 0)))
                self.files.setItem(j, 3, item(flag, QColor(240, 150, 60) if flag else None))
            self.diff.setPlainText(diff)
            self.checks.setText("Checks:\n" + checks)
        self.run(lambda: (core.pr_files(c, n), core.pr_diff(c, n), core.pr_checks(c, n)), got, f"Loading pull request #{n}")

    def show_pr(self, p):
        self.cur = p
        for b in self.buttons:
            b.setEnabled(p is not None)
        self.files.setRowCount(0)
        self.diff.setPlainText("")
        self.checks.setText("")
        if p is None:
            self.head.setText("Pick a pull request on the left. Mod authors open them to add or update their mods.")
            self.body.setPlainText("")
            return
        merge = {"MERGEABLE": "can be merged", "CONFLICTING": "has conflicts: the author has to update it"}.get(p.get("mergeable"), "mergeability unknown")
        self.head.setText(f"#{p['number']}  {p['title']}\nby {(p.get('author') or {}).get('login', '?')}  ·  branch {p.get('headRefName', '')}  ·  {merge}")
        self.body.setPlainText(p.get("body") or "(no description)")

    def merge(self):
        p = self.cur
        flagged = [self.files.item(j, 0).text() for j in range(self.files.rowCount()) if self.files.item(j, 3).text()]
        warn = ("\n\nFiles to look at closely:\n" + "\n".join(flagged)) if flagged else ""
        if QMessageBox.question(self, "Merge", f"Merge #{p['number']} \"{p['title']}\" into Condiment-Mods (squash)? "
                                f"Players see it on their next refresh.{warn}") != QMessageBox.StandardButton.Yes:
            return
        self.run(lambda: core.merge_pr(core.load_config(), p["number"]), lambda out: (self.win.status(f"Merged #{p['number']}.", 8000), self.refresh(), self.win.ratings.refresh()), "Merging")

    def comment(self):
        p = self.cur
        text, ok = QInputDialog.getMultiLineText(self, "Comment", f"Comment on #{p['number']} (the author sees it):")
        if ok and text.strip():
            self.run(lambda: core.comment_pr(core.load_config(), p["number"], text), lambda out: self.win.status("Commented.", 5000), "Commenting")

    def close_pr(self):
        p = self.cur
        text, ok = QInputDialog.getMultiLineText(self, "Close", f"Close #{p['number']} without merging. Say why (optional, the author sees it):")
        if ok:
            self.run(lambda: core.close_pr(core.load_config(), p["number"], text), lambda out: (self.win.status(f"Closed #{p['number']}.", 5000), self.refresh()), "Closing")

    def browse(self):
        if self.cur:
            webbrowser.open(self.cur["url"])


# ------------------------------------------------------------------ Settings
class SettingsTab(Base):
    def __init__(self, win):
        super().__init__(win)
        c = core.load_config()
        form = QFormLayout()
        self.fields = {}
        for key, label, secret in (("inbox", "Report inbox address", False), ("token", "Inbox admin token", True),
                                   ("mods_repo", "Condiment-Mods folder", False), ("github", "GitHub repo", False),
                                   ("git_name", "Git name", False), ("git_email", "Git email", False),
                                   ("private_strings", "Private strings file", False)):
            f = QLineEdit(c.get(key, ""))
            if secret:
                f.setEchoMode(QLineEdit.EchoMode.Password)
            self.fields[key] = f
            form.addRow(label, f)
        save = QPushButton("Save settings")
        save.clicked.connect(self.save)
        players = QGroupBox("The Report mod... button for players")
        pv = QVBoxLayout(players)
        self.state = QLabel()
        self.state.setWordWrap(True)
        prow = QHBoxLayout()
        on = QPushButton("Turn it on (uses the inbox address above)")
        on.clicked.connect(lambda: self.players(True))
        off = QPushButton("Turn it off")
        off.clicked.connect(lambda: self.players(False))
        prow.addWidget(on)
        prow.addWidget(off)
        prow.addStretch(1)
        pv.addWidget(self.state)
        pv.addLayout(prow)
        v = QVBoxLayout(self)
        v.addLayout(form)
        v.addWidget(save, alignment=Qt.AlignmentFlag.AlignLeft)
        v.addWidget(players)
        v.addWidget(QLabel(f"Settings: {core.CONFIG}\nReports and logs: {core.DATA_DIR}"))
        v.addStretch(1)
        self.show_state()

    def save(self):
        c = core.load_config()
        for k, f in self.fields.items():
            c[k] = f.text().strip()
        if c["inbox"] and not c["inbox"].startswith("https://"):
            QMessageBox.warning(self, "Condiment Review", "The inbox address starts with https://")
            return
        core.save_config(c)
        self.win.status("Settings saved.", 3000)
        self.show_state()

    def show_state(self):
        try:
            url = core.load_ratings(core.load_config()).get("reports", "")
        except Exception:
            url = ""
        self.state.setText(("On: patchers send reports to " + url if url else "Off: patchers don't show the button.")
                           + "\nIt's the \"reports\" line in quest-ratings.json, so it takes effect once you push from the Ratings tab.")

    def players(self, on):
        c = core.load_config()
        if on and not c["inbox"].startswith("https://"):
            QMessageBox.warning(self, "Condiment Review", "Save the inbox address first.")
            return
        core.set_reports_address(c, c["inbox"] if on else "")
        self.show_state()
        self.win.ratings.refresh()
        self.win.status("Changed quest-ratings.json: push it from the Ratings tab.", 6000)


# ------------------------------------------------------------------ window
class TextDialog(QDialog):
    def __init__(self, parent, title, text, ok=None):
        super().__init__(parent)
        self.setWindowTitle(title)
        self.resize(900, 600)
        t = plain(mono_font=True)
        t.setPlainText(text)
        bb = QDialogButtonBox()
        if ok:
            bb.addButton(ok, QDialogButtonBox.ButtonRole.AcceptRole)
            bb.addButton(QDialogButtonBox.StandardButton.Cancel)
        else:
            bb.addButton(QDialogButtonBox.StandardButton.Close)
        bb.accepted.connect(self.accept)
        bb.rejected.connect(self.reject)
        v = QVBoxLayout(self)
        v.addWidget(t)
        v.addWidget(bb)


class Window(QMainWindow):
    def __init__(self):
        super().__init__()
        self.setWindowTitle("Condiment Review")
        self.resize(1440, 900)
        self.tabs = QTabWidget()
        self.ratings = RatingsTab(self)
        self.reports = ReportsTab(self)
        self.pulls = PullsTab(self)
        self.settings = SettingsTab(self)
        self.tabs.addTab(self.reports, "Reports")
        self.tabs.addTab(self.ratings, "Ratings")
        self.tabs.addTab(self.pulls, "Pull requests")
        self.tabs.addTab(self.settings, "Settings")
        self.tabs.currentChanged.connect(self.tab_changed)
        self.setCentralWidget(self.tabs)
        self.loaded_prs = False
        c = core.load_config()
        if c["inbox"] and c["token"]:
            self.reports.pull()

    def tab_changed(self, i):
        if self.tabs.widget(i) is self.pulls and not self.loaded_prs:
            self.loaded_prs = True
            self.pulls.refresh()
        if self.tabs.widget(i) is self.ratings:
            self.ratings.refresh()

    def set_badge(self, n):
        self.tabs.setTabText(0, f"Reports ({n} new)" if n else "Reports")

    def status(self, text, ms=0):
        self.statusBar().showMessage(text, ms)


def main():
    app = QApplication(sys.argv)
    app.setApplicationName("Condiment Review")
    app.setDesktopFileName("condiment-review")
    w = Window()
    w.show()
    sys.exit(app.exec())


if __name__ == "__main__":
    main()

"""hd-advice-coverage-0101: every item asked again until it has a file, an answer or a clear reason.

Each cause from the card is proven here before its fix: a retry that stops after two tries, a question routed to
its own asker, a file written under another name read as "nothing came", a 20 s scan budget that always cuts the
same later panes, and a question identity that moves with spacing or a timer.
"""

import contextlib
import itertools
import unittest
from unittest.mock import patch

import test_advice
import test_hd_advice_coverage
from test_advice import put


class _Advice(test_advice.Advice):
    __test__ = False


class _Coverage(test_hd_advice_coverage.CoverageRig):
    __test__ = False


@contextlib.contextmanager
def advice():
    case = _Advice()
    case.setUp()
    try:
        yield case
    finally:
        case.doCleanups()


@contextlib.contextmanager
def coverage():
    case = _Coverage()
    case.setUp()
    try:
        yield case
    finally:
        case.doCleanups()


def test_idle_retries_after_two_until_an_outcome():
    with advice() as self:
        self.a.execute("config", dict(mode="idle"))
        self.step(0, 3)
        self.w = self.a.Worker()
        # First ask at once, second after 300 s, third 600 s after that, not never.
        self.step(4, 302, 303, 306, 905, 906, 907, 908, 909)
        assert self.log("targets").split() == ["lead", "lead", "lead"]


def test_idle_retry_stops_once_a_file_answers():
    with advice() as self:
        self.a.execute("config", dict(mode="idle"))
        self.step(0, 3)
        self.w = self.a.Worker()
        self.step(4, 302, 303, 306)
        item = self.w.questions["writer"]
        put(self.a.SUGGESTIONS / (item["id"] + ".json"),
            dict(v=2, id=item["id"], digest=item["digest"], pane=item["pane"],
                 question=item["question"], answer="Read", reason="Fine.", by="lead"))
        self.step(906, 907)
        assert self.log("targets").split() == ["lead", "lead"]


def test_the_asker_is_never_asked_its_own_question():
    with coverage() as self:
        self.fresh()
        self.clear_queue()
        self.panes = {"lead": self.pane("lead", "opencode", "blocked")}
        self.screen("lead", self.screens["perm"])
        put(self.a.STARTUP, dict(agents={"lead": {}}))
        put(self.a.COORD, dict(version=1, coordinator="lead", pane_id="lead", settings=dict(order=["lead"])))
        self.a.execute("config", dict(mode="always", agents=["lead"]))
        tabs = [dict(tab_id=p["tab_id"], label=n) for n, p in self.panes.items()]
        put(self.root / "snapshot", dict(result=dict(snapshot=dict(agents=list(self.panes.values()), tabs=tabs))))
        self.round(0)
        assert self.log("targets").strip() == "", "the asker was asked its own question"
        item = self.w.questions["lead"]
        key = self.a.digest(item["id"] + ":" + item["digest"])
        assert self.w.reasons.get(key) == self.a.OWN_QUESTION


def test_a_file_under_another_name_is_a_file_not_nothing():
    with advice() as self:
        self.a.execute("config", dict(mode="idle"))
        self.step(0, 3)
        self.w = self.a.Worker()
        self.step(4)
        item = self.w.questions["writer"]
        key = self.a.digest(item["id"] + ":" + item["digest"])
        put(self.a.SUGGESTIONS / "stand-in.json",
            dict(v=2, id="stand-in", digest=item["digest"], pane=item["pane"],
                 question=item["question"], answer="Read", reason="Fine.", by="other"))
        self.step(5)
        times = self.a.info()["times"].get(key)
        assert times is not None, "the item was dropped"
        assert times[2] == 0, "an unusable file must not read as an answer"
        assert self.a.info()["outcomes"][key]["outcome"] == "file"


def test_nothing_came_is_recorded_as_none():
    with advice() as self:
        self.a.execute("config", dict(mode="idle"))
        self.step(0, 3)
        self.w = self.a.Worker()
        self.step(4)
        item = self.w.questions["writer"]
        key = self.a.digest(item["id"] + ":" + item["digest"])
        self.step(5)
        assert self.a.info()["outcomes"][key]["outcome"] == "asked"
        assert self.a.info()["times"][key][2] == 0


def test_spacing_and_a_timer_do_not_change_identity():
    with advice() as self:
        p = self.pane("pi", "idle")
        p["agent"] = "pi"
        base = "Choose a color?\n→ Red\n  Blue\n↑↓ navigate  enter select"
        moved = "Choose a color? (4s)\n→   Red\n   Blue\n↑↓ navigate  enter select"
        first = self.a.question(dict(p, pane_id="p"), base, worker=True)
        second = self.a.question(dict(p, pane_id="p"), moved, worker=True)
        assert first is not None and second is not None
        assert first["id"] == second["id"]
        assert first["digest"] == second["digest"]


def test_the_twenty_second_budget_does_not_always_cut_the_same_later_panes():
    with coverage() as self:
        n = 30
        self.fresh()
        self.clear_queue()
        names = [f"p{i}" for i in range(n)]
        self.panes = {name: self.pane(name, "pi", "blocked") for name in names}
        for p in self.panes.values():
            p["tab"] = p["tab_id"]
        for name in names:
            self.screen(name, f"Question {name}?\n→ Yes\n  No\n↑↓ navigate  enter select")
        tabs = [dict(tab_id=p["tab_id"], label=name) for name, p in self.panes.items()]
        put(self.root / "snapshot", dict(result=dict(snapshot=dict(agents=list(self.panes.values()), tabs=tabs))))
        put(self.a.STARTUP, dict(agents={name: {} for name in names}))
        self.a.execute("config", dict(mode="always", agents=names))
        cfg = self.a.settings(self.a.read(self.a.STATE / "config"))
        setup = self.a.read(self.a.STARTUP)
        clock = itertools.count(0, 0.5)
        with patch.object(self.a, "screen", side_effect=lambda _h, pid: (self.root / ("screen-" + pid)).read_text()), \
             patch.object(self.a.time, "monotonic", side_effect=lambda: next(clock)):
            self.w.scan(self.panes, cfg, setup, 1000)
            self.w.scan(self.panes, cfg, setup, 1001)
        assert len(self.w.questions) == n, "some panes were never scanned"


def test_a_made_up_day_ends_with_no_item_without_an_outcome():
    import json
    from unittest.mock import patch
    with coverage() as self:
        self.fresh()
        self.clear_queue()
        agents = {"lead": ("claude", "idle"), "other": ("writer", "idle"),
                  "q1": ("claude", "blocked"), "q2": ("opencode", "blocked"),
                  "q3": ("pi", "blocked"), "q4": ("codex", "blocked")}
        self.panes = {n: self.pane(n, a, s) for n, (a, s) in agents.items()}
        put(self.a.STARTUP, dict(agents={n: {} for n in agents}))
        put(self.a.COORD, dict(version=1, coordinator="lead", pane_id="lead",
                               settings=dict(order=["lead", "other"])))
        self.a.execute("config", dict(mode="always", agents=list(agents)))
        tabs = [dict(tab_id=p["tab_id"], label=n) for n, p in self.panes.items()]
        snap = dict(result=dict(snapshot=dict(agents=list(self.panes.values()), tabs=tabs)))
        screens = {n: "Ready.\n❯" for n in agents}
        rows = [dict(pane="q1", tab="q1", agent="claude", id=f"R-{i}", digest=f"{i:064x}",
                     command=f"look {i}", status="open", cut=False) for i in range(25)]

        def fake_call(_prog, *args, **_kw):
            if args[:2] == ("api", "snapshot"):
                return json.dumps(snap)
            if args[:2] == ("pane", "read"):
                return screens[args[2]]
            if args[:2] == ("user-ask-queue", "list") or args[:1] == ("list",):
                return json.dumps(dict(items=rows))
            raise AssertionError(args)

        sent = []

        def fake_submit(args, _hb):
            sent.append(args[1])
            return True

        seen = {}
        templates = {
            "q1": lambda k: f"Question {k}?\n1. Yes\n2. No",
            "q2": lambda k: f"△ Permission required\n# Sample {k}\n$ run {k}\n Allow once   Always allow   Reject\n",
            "q3": lambda k: f"Question {k}?\n→ Yes\n  No\n↑↓ navigate  enter select",
            "q4": lambda k: f"Question {k}?\n› 1. Yes\n  2. No\nenter to submit answer",
        }
        with patch.object(self.a, "call", side_effect=fake_call), \
             patch.object(self.a, "submit", side_effect=fake_submit):
            k = 0
            for block in range(12):
                for n, tpl in templates.items():
                    screens[n] = tpl(k)
                k += 1
                for t in range(block * 30, block * 30 + 30, 3):
                    self.round(t)
                    for item in list(self.w.questions.values()) + list(self.w.requests.values()):
                        seen[self.a.digest(item["id"] + ":" + item["digest"])] = item
                if block == 4:  # handover mid-day
                    put(self.a.COORD, dict(version=1, coordinator="other", pane_id="other",
                                           settings=dict(order=["lead", "other"])))
                    snap["result"]["snapshot"]["agents"] = list(self.panes.values())
                if block == 6:  # the worker restarts
                    self.w = self.new_worker()
            # A few answers, one rejection, one stand-in file.
            items = list(seen.values())
            qs = [it for it in items if "question" in it]
            for item in qs[:8]:
                put(self.a.SUGGESTIONS / (item["id"] + ".json"),
                    dict(v=2, id=item["id"], digest=item["digest"], pane=item["pane"],
                         question=" ".join(item["question"].split()), answer="Yes", reason="Fine.", by="lead"))
            if len(qs) > 8:
                bad = qs[8]
                put(self.a.SUGGESTIONS / (bad["id"] + ".json"),
                    dict(v=2, id=bad["id"], digest=bad["digest"], pane=bad["pane"],
                         question=" ".join(bad["question"].split()), answer="Nope", reason="No.", by="lead"))
            if len(qs) > 9:
                other = qs[9]
                put(self.a.SUGGESTIONS / "stand-in.json",
                    dict(v=2, id="stand-in", digest=other["digest"], pane=other["pane"],
                         question=" ".join(other["question"].split()), answer="Yes", reason="Fine.", by="other"))
            for t in range(360, 420, 3):
                self.round(t)

        info = self.a.info()
        outcomes, times, reasons = info["outcomes"], info["times"], info.get("reasons", {})
        assert len(seen) >= 60, f"only {len(seen)} items replayed"
        missing = [key for key in seen if outcomes.get(key, {}).get("outcome") == "none"
                   and not reasons.get(key) and key not in times]
        assert not missing, f"{len(missing)} items without an outcome"


def test_a_rejected_file_still_gets_another_try():
    with advice() as self:
        self.a.execute("config", dict(mode="idle"))
        self.step(0, 3)
        self.w = self.a.Worker()
        self.step(4)
        item = self.w.questions["writer"]
        put(self.a.SUGGESTIONS / (item["id"] + ".json"),
            dict(v=2, id=item["id"], digest=item["digest"], pane=item["pane"],
                 question=item["question"], answer="Nope", reason="No.", by="lead"))
        self.step(306, 309)
        assert len(self.log("targets").split()) >= 2, "a rejected file ended the item"
        key = self.a.digest(item["id"] + ":" + item["digest"])
        assert self.a.info()["times"][key][2] == 0
        assert self.a.info()["outcomes"][key]["outcome"] == "file"


def test_a_good_answer_is_recorded_answered():
    with advice() as self:
        self.a.execute("config", dict(mode="idle"))
        self.step(0, 3)
        self.w = self.a.Worker()
        self.step(4)
        item = self.w.questions["writer"]
        put(self.a.SUGGESTIONS / (item["id"] + ".json"),
            dict(v=2, id=item["id"], digest=item["digest"], pane=item["pane"],
                 question=item["question"], answer="Read", reason="Fine.", by="lead"))
        self.step(5)
        key = self.a.digest(item["id"] + ":" + item["digest"])
        assert self.a.info()["outcomes"][key]["outcome"] == "answered"
        assert self.a.info()["times"][key][2] != 0


if __name__ == "__main__":
    unittest.main()

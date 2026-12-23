import contextlib
import fcntl
import io
import json
import os
import platform
import re
import shutil
import signal
import stat
import subprocess
import sys
import tempfile
import threading
import time
import unittest
import uuid
from pathlib import Path
from unittest import mock

import merge
import review

PR = {"isCrossRepository": False, "state": "OPEN", "isDraft": False, "baseRefName": "main"}


# 실제 프로세스로 실행되는 가짜 codex. 같은 폴더의 plan.json에 적힌 대로 움직이고 받은 입력을 seen/에 남긴다.
# holds면 seen/release가 생길 때까지 기다린다. LIMIT초가 지나면 정상 결과를 남기고 스스로 끝나므로, 끝내지 않고
# 기다리기만 한 구현은 멈추지 않고 실패한다. LIMIT는 무한 대기를 막는 상한일 뿐이다.
LIMIT = 8
FAKE_CODEX = """#!{python}
import json, os, re, signal, sys, time
from pathlib import Path

signal.alarm({limit} * 2)
home = Path(__file__).parent
seen = home / "seen"
prompt = sys.stdin.read()
reviewer = re.findall(r"review/([a-z]+)[.]md", prompt.replace("review/common.md", ""))[0]
plan = json.loads((home / "plan.json").read_text())
plan = {{**plan["all"], **plan.get(reviewer, {{}})}}


def leave(name, value):
    (seen / (name + ".tmp")).write_text(json.dumps(value))
    (seen / (name + ".tmp")).rename(seen / name)


print(plan["says"], flush=True)
print(plan["says"], file=sys.stderr, flush=True)
leave(reviewer + ".started", {{"pid": os.getpid(), "argv": sys.argv[1:], "env": dict(os.environ), "prompt": prompt}})
end = time.monotonic() + {limit}
while plan["holds"] and not (seen / "release").exists() and time.monotonic() < end:
    if not Path(__file__).exists():
        os._exit(1)
    time.sleep(0.02)
if plan["needs_caffeinate"]:
    while not (seen / "caffeinate").exists() and time.monotonic() < end:
        time.sleep(0.02)
    if not (seen / "caffeinate").exists() or (seen / "caffeinate.ended").exists():
        sys.exit(1)
Path(sys.argv[sys.argv.index("-o") + 1]).write_text(plan["result"], encoding="utf-8")
leave(reviewer + ".finished", time.time())
sys.exit(plan["exit"])
"""
# 실제 caffeinate -w처럼 검증하는 프로세스보다 먼저 끝나지 않는다. 테스트 폴더가 지워지거나 LIMIT초쯤 지나면 끝난다.
FAKE_CAFFEINATE = """#!/bin/sh
cd "{home}" || exit 1
printf '%s\\n' "$@" > seen/caffeinate.tmp
/bin/mv seen/caffeinate.tmp seen/caffeinate
n=0
while [ -e codex ] && [ $n -lt {ticks} ]; do /bin/sleep 0.05; n=$((n + 1)); done
[ -e codex ] && : > seen/caffeinate.ended
exit 0
"""
LEAK = "LEAKED-FILE-CONTENT"
# 별도 프로세스에서 검증하고, 끝난 뒤 회수하지 않은 에이전트를 기록한다. 인자는 기록 파일과 seen 폴더다.
INTERRUPTED = """
import json, os, signal, sys
from pathlib import Path
import test_review

def record(kind, value):
    with open(sys.argv[1], "a", encoding="utf-8") as events:
        print(json.dumps([kind, value]), file=events)

# 백그라운드로 실행한 셸에서 물려받은 SIGINT 무시를 되돌린다.
signal.signal(signal.SIGINT, signal.default_int_handler)
try:
    code = test_review.verify(record)
finally:
    for started in Path(sys.argv[2]).glob("*.started"):
        try:
            os.waitpid(json.loads(started.read_text())["pid"], os.WNOHANG)
            record("left", started.stem)
        except ChildProcessError:
            pass
sys.exit(code)
"""


def executable(path, text, mode=0o755):
    path.write_text(text)
    path.chmod(mode)


def setUpModule():
    """어느 테스트도 실제 caffeinate를 실행하거나 시스템 임시 폴더에 파일을 남기지 않게 한다."""
    global shared, patches
    shared = Path(tempfile.mkdtemp()).resolve()
    executable(shared / "caffeinate", "#!/bin/sh\nexit 0\n")
    patches = (mock.patch.object(tempfile, "tempdir", str(shared)),
               mock.patch.dict(os.environ, {"PATH": f"{shared}{os.pathsep}{os.environ['PATH']}"}))
    for patch in patches:
        patch.start()


def tearDownModule():
    for patch in patches:
        patch.stop()
    shutil.rmtree(shared)


class SleepingClock:
    """잠자기 뒤처럼 time()만 건너뛴다. review가 보는 time 모듈만 대체하므로 다른 모듈의 시간은 그대로다."""

    def __init__(self, seconds, asleep, survived=lambda: None):
        """survived: 깬 뒤의 시각을 한 번 보고도 에이전트를 끝내지 않고 다시 시각을 재면 부른다."""
        self.seconds, self.asleep, self.survived, self.woken = seconds, asleep, survived, False

    def __getattr__(self, name):
        return getattr(time, name)

    def time(self):
        if not self.asleep():
            return time.time()
        if self.woken:
            self.survived()
        self.woken = True
        return time.time() + self.seconds


def verify(record):
    """PR 하나를 처음부터 끝까지 검증한다. GitHub과 Git만 대체하고, 남긴 상태와 댓글을 record에 넘긴다."""
    def run(*args, **kwargs):
        if args[:3] == ("gh", "repo", "view"):
            return "https://example.test/o/r"
        if args[:3] == ("gh", "pr", "view"):
            return json.dumps({**PR, "title": "t", "body": "b", "headRefOid": "abc",
                               "url": "https://example.test/o/r/pull/7"})
        if "--input" in args:
            record("comment", json.loads(kwargs["input"])["body"])
        for arg in args:
            if arg.startswith("state="):
                record("state", arg.removeprefix("state="))
        return ""

    with mock.patch.multiple(review, run=run, merge_commit=lambda *_: "m", snapshot=mock.DEFAULT):
        return review.main("7")


def human(reason):
    return {**result(), "needs_human": reason}


def finding(severity="blocking", **changes):
    return {"severity": severity, "file": "a/B.java", "line": 3, "title": "제목",
            "scenario": "문제", "suggestion": "제안", **changes}


def result(*findings):
    return {"summary": "확인함", "needs_human": "", "findings": list(findings)}


class VerdictTest(unittest.TestCase):
    def state(self, results):
        return review.render(results, "abcdef1234", "https://example.test/r")[0]

    def test_passes_only_without_blocking_findings(self):
        self.assertEqual("success", self.state({"security": result()}))
        self.assertEqual("success", self.state({"security": result(finding("advisory"))}))
        self.assertEqual("failure", self.state({"security": result(), "tests": result(finding())}))

    def test_missing_result_never_passes(self):
        self.assertEqual("error", self.state({"security": result(), "tests": None}))
        self.assertEqual("error", self.state({}))

    def test_comment_neutralizes_mentions_and_markers(self):
        body = review.render({"security": result(finding(title="@someone <!-- x"))}, "abcdef1", "r")[2]
        self.assertNotIn("@someone", body)
        self.assertEqual(1, body.count("<!--"))

    def test_malformed_output_is_rejected(self):
        for bad in ("", "{}", '{"summary":"s"}', '{"summary":"s","findings":[]}', json.dumps(result(finding("critical"))),
                    '{"summary":"s","needs_human":"","findings":{}}', '{"summary":"s","needs_human":"","findings":""}',
                    json.dumps(result(finding(line="3"))), json.dumps(result(finding(title=None))),
                    json.dumps(result({"severity": "blocking"}))):
            with self.assertRaises((ValueError, KeyError, TypeError)):
                review.parse(bad)
        self.assertEqual(1, len(review.parse(json.dumps(result(finding())))["findings"]))


class RunTest(unittest.TestCase):
    def test_every_field_is_always_covered(self):
        asked = []
        with mock.patch.object(review, "snapshot"), contextlib.redirect_stdout(io.StringIO()), \
                mock.patch.object(review, "ask_codex", lambda reviewer, *_: asked.append(reviewer) or result()):
            results = review.inspect({"url": "u", "headRefOid": "abc"}, "m", None)
        expected = {"quality", "correctness", "security", "tests", "design", "database"}
        self.assertEqual(expected, set(asked))
        self.assertEqual(expected, set(results))
        for reviewer in expected:
            self.assertTrue((review.Path(review.__file__).parent.parent / "review" / f"{reviewer}.md").is_file())

    def test_reviews_of_one_pull_request_never_overlap(self):
        entered, release, order = threading.Event(), threading.Event(), []

        def slow(number, _):
            order.append("start")
            entered.set()
            release.wait(5)
            order.append("end")
            return 0

        url = f"https://example.test/lock/{uuid.uuid4()}"
        real, attempts = fcntl.flock, []

        def flock(*args):
            attempts.append(args)
            if len(attempts) == 2:
                waiting.set()
            real(*args)

        waiting = threading.Event()
        with mock.patch.object(review, "run", lambda *_: url), mock.patch.object(review, "review", slow), \
                mock.patch.object(review.fcntl, "flock", flock):
            threads = [threading.Thread(target=review.main, args=("7",)) for _ in range(2)]
            threads[0].start()
            self.assertTrue(entered.wait(5))
            threads[1].start()
            self.assertTrue(waiting.wait(5))
            threads[1].join(0.2)
            self.assertEqual(["start"], order)
            release.set()
            for thread in threads:
                thread.join(5)
        self.assertEqual(["start", "end", "start", "end"], order)

    def test_waits_until_the_merge_commit_contains_the_new_head(self):
        def run(*args, **_):
            return f"m-{self.heads[0]} base {self.heads.pop(0)}" if "rev-list" in args else ""

        with mock.patch.object(review, "run", run), mock.patch.object(review.time, "sleep"):
            self.heads = ["old", "old", "new"]
            self.assertEqual("m-new", review.merge_commit("7", "new"))
            self.heads = ["old"] * 12
            with self.assertRaises(review.Stop):
                review.merge_commit("7", "new")

    def test_untrusted_or_unready_pr_is_refused(self):
        review.check_pr(PR)
        for change in ({"isCrossRepository": True}, {"isDraft": True}, {"state": "MERGED"}, {"baseRefName": "dev"}):
            with self.assertRaises(review.Stop):
                review.check_pr({**PR, **change})


class AgentTest(unittest.TestCase):
    """가짜 codex를 실제 프로세스로 띄워 확인한다. PATH에는 가짜 명령만 있다."""

    def setUp(self):
        self.root = Path(tempfile.mkdtemp()).resolve()
        self.addCleanup(shutil.rmtree, self.root)
        self.bin, self.temp, self.output = self.root / "bin", self.root / "temp", self.root / "output"
        for folder in (self.bin, self.bin / "seen", self.temp, self.output):
            folder.mkdir()
        self.codex = self.bin / "codex"
        executable(self.codex, FAKE_CODEX.format(python=sys.executable, limit=LIMIT))
        # 폴더를 지우기 전에 먼저 지워서, 아직 남은 가짜 프로세스가 스스로 끝나게 한다.
        self.addCleanup(self.codex.unlink, missing_ok=True)
        executable(self.bin / "caffeinate", FAKE_CAFFEINATE.format(home=self.bin, ticks=LIMIT * 20))
        self.plan()
        for patch in (mock.patch.object(tempfile, "tempdir", str(self.temp)),
                      mock.patch.dict(os.environ, {"PATH": str(self.bin)})):
            patch.start()
            self.addCleanup(patch.stop)

    def plan(self, reviewers=None, **changes):
        every = {"exit": 0, "holds": False, "says": "", "needs_caffeinate": False,
                 "result": json.dumps(result(finding("advisory"))), **changes}
        (self.bin / "plan.json").write_text(json.dumps({"all": every, **(reviewers or {})}))

    def seen(self, name):
        path = self.bin / "seen" / name
        return json.loads(path.read_text()) if path.exists() else None

    def running(self, reviewer):
        """실행된 지 0.3초가 지났는지 본다. 구현이 시작 시각을 잰 뒤에 시계를 건너뛰게 하려는 여유다."""
        started = self.bin / "seen" / f"{reviewer}.started"
        return started.exists() and time.time() - started.stat().st_mtime > 0.3

    def ask(self, output=None):
        """(결과, 터미널 출력)을 반환한다."""
        shown = io.StringIO()
        with contextlib.redirect_stdout(shown), contextlib.redirect_stderr(shown):
            data = review.ask_codex("tests", self.root, output or self.output)
        return data, shown.getvalue()

    def verify(self):
        """(종료 코드, 터미널 출력)을 반환한다."""
        self.states, self.comments, shown = [], [], io.StringIO()
        with contextlib.redirect_stdout(shown), contextlib.redirect_stderr(shown):
            code = verify(lambda kind, value: (self.states if kind == "state" else self.comments).append(value))
        return code, shown.getvalue()

    def kept_logs(self):
        return [p for p in self.temp.rglob("*") if p.is_file() and not p.is_symlink() and LEAK in p.read_text()]

    def assert_ended_early(self, reviewer):
        started = self.seen(f"{reviewer}.started")
        self.assertIsNotNone(started, "codex가 실행되지 않음")
        self.assertIsNone(self.seen(f"{reviewer}.finished"), "프로세스를 끝내지 않고 기다림")
        # 회수하지 않은 프로세스는 끝났어도 신호를 받을 수 있다.
        with self.assertRaises(ProcessLookupError, msg="프로세스가 남아 있거나 회수되지 않음"):
            os.kill(started["pid"], 0)

    def test_agent_receives_the_prompt_and_its_result_is_used_without_delay(self):
        data, _ = self.ask()
        returned = time.time()
        self.assertEqual(result(finding("advisory")), data)
        self.assertLess(returned - self.seen("tests.finished"), 2.5)
        started = self.seen("tests.started")
        for name in ("common", "tests"):
            self.assertIn(f".github/review/{name}.md", started["prompt"])
        argv = started["argv"]
        self.assertEqual("exec", argv[0])
        self.assertEqual("read-only", argv[argv.index("--sandbox") + 1])
        self.assertEqual(str(self.root), argv[argv.index("-C") + 1])

    def test_codex_does_not_receive_application_secrets(self):
        with mock.patch.dict(os.environ, {"DB_PASSWORD": "x", "GH_TOKEN": "x", "CODEX_HOME": "/codex-home"}):
            given = dict(os.environ)
            self.assertIsNotNone(self.ask()[0])
        env = self.seen("tests.started")["env"]
        self.assertEqual(str(self.bin), env["PATH"])
        self.assertEqual("/codex-home", env["CODEX_HOME"])
        self.assertFalse({"DB_PASSWORD", "GH_TOKEN"} & set(env))
        # 뒤의 둘은 넘기지 않아도 Python과 macOS가 자식 프로세스에 스스로 넣는다.
        added = {"LC_CTYPE", "__CF_USER_TEXT_ENCODING"}
        self.assertEqual(set(), set(given) & set(env) - set(review.CODEX_ENV) - added)

    def test_failed_agent_has_no_result(self):
        self.plan(exit=3)  # 올바른 결과 파일을 남겼어도 실패다.
        self.assertIsNone(self.ask()[0])
        self.assertIsNotNone(self.seen("tests.finished"))
        self.codex.unlink()
        self.assertIsNone(self.ask()[0])

    def test_agent_over_the_limit_is_ended_right_after_waking_up(self):
        self.plan(holds=True, says=LEAK)
        clock = SleepingClock(review.TIMEOUT + 60, lambda: self.running("tests"))
        with mock.patch.object(review, "time", clock):
            data, shown = self.ask()
        self.assertIsNone(data)
        self.assert_ended_early("tests")
        self.assertNotIn(LEAK, shown)
        self.assertEqual([True], [str(log) in shown for log in self.kept_logs()])

    def test_agent_within_the_limit_survives_a_short_sleep(self):
        self.plan(holds=True)
        clock = SleepingClock(review.TIMEOUT - 120, lambda: self.running("tests"),
                              survived=(self.bin / "seen" / "release").touch)
        with mock.patch.object(review, "time", clock):
            self.assertEqual(result(finding("advisory")), self.ask()[0])

    def test_one_agent_over_the_limit_leaves_the_review_incomplete(self):
        self.plan({"security": {"holds": True}})
        returned, ask = [], review.ask_codex

        def counted(*args):
            data = ask(*args)
            returned.append(args[0])
            return data

        clock = SleepingClock(review.TIMEOUT + 60,
                              lambda: len(returned) >= len(review.NAMES) - 1 and self.running("security"))
        with mock.patch.object(review, "ask_codex", counted), mock.patch.object(review, "time", clock):
            code, _ = self.verify()
        self.assert_ended_early("security")
        self.assertEqual(2, code)
        self.assertEqual(["pending", "error"], self.states)
        self.assertEqual("security", returned[-1])
        self.assertEqual(1, self.comments[0].count("검증이 끝나지 않음"))

    def test_interrupt_ends_every_agent_and_never_records_success(self):
        self.plan(holds=True)
        events, shown = self.root / "events", self.root / "shown"
        with shown.open("w") as stream:
            process = subprocess.Popen(
                [sys.executable, "-c", INTERRUPTED, str(events), str(self.bin / "seen")],
                cwd=Path(__file__).parent, stdout=stream, stderr=subprocess.STDOUT, start_new_session=True,
                env={**os.environ, "TMPDIR": str(self.temp), "PYTHONDONTWRITEBYTECODE": "1", "PYTHONUTF8": "1"})
        self.addCleanup(process.wait)
        self.addCleanup(process.kill)
        end = time.monotonic() + LIMIT
        while not all(self.seen(f"{name}.started") for name in review.NAMES) and time.monotonic() < end:
            time.sleep(0.02)
        process.send_signal(signal.SIGINT)  # 터미널의 Ctrl+C와 달리 에이전트에는 보내지 않는다.
        try:
            code = process.wait(timeout=5)
        except subprocess.TimeoutExpired:
            self.fail("Ctrl+C를 받고도 끝나지 않음")
        for name in review.NAMES:
            self.assert_ended_early(name)
        self.assertNotEqual(0, code, shown.read_text(encoding="utf-8"))
        # left가 있으면 에이전트를 회수하지 않은 것이다.
        self.assertEqual([["state", "pending"], ["state", "error"]],
                         [json.loads(line) for line in events.read_text().splitlines()])

    def test_macos_does_not_idle_sleep_during_the_review(self):
        self.plan(needs_caffeinate=True)
        with mock.patch.object(sys, "platform", "darwin"), mock.patch.object(platform, "system", lambda: "Darwin"):
            code, shown = self.verify()
        self.assertEqual(0, code, shown)  # caffeinate가 실행 중이어야 가짜 codex가 성공한다.
        self.assertEqual(["-i", "-w", str(os.getpid())], (self.bin / "seen" / "caffeinate").read_text().split())

    def test_review_continues_without_caffeinate(self):
        caffeinate = self.bin / "caffeinate"
        with mock.patch.object(sys, "platform", "darwin"), mock.patch.object(platform, "system", lambda: "Darwin"):
            executable(caffeinate, "#!/bin/sh\nexit 1\n")
            self.assertEqual(0, self.verify()[0], "바로 실패함")
            caffeinate.chmod(0o644)
            self.assertEqual(0, self.verify()[0], "실행 권한 없음")
            caffeinate.unlink()
            self.assertEqual(0, self.verify()[0], "명령 없음")

    def test_failed_log_is_kept_privately_and_never_shown(self):
        self.plan({"tests": {"exit": 1, "says": LEAK}})
        code, shown = self.verify()
        self.assertEqual(2, code)
        self.assertNotIn(LEAK, shown)
        logs = self.kept_logs()  # 검증용 임시 폴더는 이미 지워졌다.
        self.assertEqual(1, len(logs), "로그가 보관되지 않음")
        self.assertEqual(0o600, stat.S_IMODE(logs[0].stat().st_mode))
        line = next(line for line in shown.splitlines() if str(logs[0]) in line)
        self.assertIn(review.NAMES["tests"], line)
        self.assertEqual(1, len(self.comments))
        for private in (LEAK, str(self.temp), logs[0].name):
            self.assertNotIn(private, self.comments[0])

    def test_failure_message_tells_the_kind_of_error(self):
        kinds = set()
        for changes in ({"exit": 1}, {"result": "{"}):
            self.plan(says=LEAK, **changes)
            data, shown = self.ask()
            self.assertIsNone(data)
            self.assertNotIn(LEAK, shown)
            self.assertIn(review.NAMES["tests"], shown)
            for log in self.kept_logs():
                shown = shown.replace(str(log), "")
            kinds.add(re.sub(r"[\W\d]+", " ", shown))
        self.assertEqual(2, len(kinds), kinds)

    def test_kept_log_never_overwrites_a_file_or_link(self):
        self.plan(exit=1, says=LEAK)
        self.ask()
        self.assertEqual(1, len(self.kept_logs()), "로그가 보관되지 않음")
        first, victim = self.kept_logs()[0], self.root / "victim"
        first.write_text("기존 파일")
        self.ask()
        self.assertEqual("기존 파일", first.read_text())
        self.assertEqual(1, len(self.kept_logs()), "두 번째 로그가 보관되지 않음")
        first.unlink()
        first.symlink_to(victim)
        self.ask()
        self.assertTrue(first.is_symlink())
        self.assertFalse(victim.exists(), "링크를 따라가 파일을 만듦")
        self.assertEqual(2, len(self.kept_logs()), "세 번째 로그가 보관되지 않음")

    def test_missing_log_or_failed_copy_still_yields_no_result(self):
        self.plan(exit=1, says=LEAK)
        with self.subTest("로그 없음"):
            data, shown = self.ask(self.root / "none")
            self.assertIsNone(data)
            self.assertIn(review.NAMES["tests"], shown)
        with self.subTest("보관 실패"), mock.patch.object(tempfile, "tempdir", str(self.codex / "none")):
            data, shown = self.ask()
            self.assertIsNone(data)
            self.assertIn(review.NAMES["tests"], shown)
            self.assertNotIn(LEAK, shown)


class RecordingTest(unittest.TestCase):
    """댓글과 상태가 어떤 순서로 기록되는지 외부 명령을 대체해 확인한다."""

    def execute(self, results, heads=("abc", "abc"), bodies=("b", "b"), comment_fails=False, later=None):
        self.events, heads, bodies = [], list(heads), list(bodies)

        def run(*args, **_):
            text = " ".join(args)
            if "/statuses/" in text:
                self.assertIn("target_url=https://example.test/o/r/pull/7", args)
                self.events.append(next(a for a in args if a.startswith("state=")).removeprefix("state="))
                self.description = next(a for a in args if a.startswith("description="))
            elif args[:3] == ("gh", "pr", "view"):
                change = later or {} if len(heads) == 1 else {}
                return json.dumps({**PR, **change, "title": "t", "body": bodies.pop(0), "headRefOid": heads.pop(0),
                                   "url": "https://example.test/o/r/pull/7"})
            elif "--input" in args:
                if comment_fails:
                    raise review.Stop("댓글 실패")
                self.events.append("comment")
            return ""

        with mock.patch.multiple(review, run=run, merge_commit=lambda *_: "m", inspect=lambda *_: results), \
                contextlib.redirect_stdout(io.StringIO()):
            return review.review("7", "https://example.test/o/r")

    def test_comment_is_written_before_the_final_status(self):
        for results, state, code in (({"tests": result()}, "success", 0), ({"tests": result(finding())}, "failure", 1),
                                     ({"tests": None}, "error", 2)):
            self.assertEqual(code, self.execute(results))
            self.assertEqual(["pending", "comment", state], self.events)

    def test_fork_is_refused_before_its_code_is_touched(self):
        fork = json.dumps({**PR, "isCrossRepository": True})
        with mock.patch.multiple(review, run=mock.Mock(return_value=fork), merge_commit=mock.DEFAULT,
                                 inspect=mock.DEFAULT) as mocks, self.assertRaises(review.Stop):
            review.review("7", "https://example.test/o/r")
        mocks["merge_commit"].assert_not_called()
        mocks["inspect"].assert_not_called()

    def test_human_request_is_passed_to_the_merge_step(self):
        self.assertEqual(0, self.execute({"security": human("게스트 세션 판정 쿼리 변경")}))
        self.assertIn(merge.AI_HUMAN, self.description)
        self.execute({"security": result()})
        self.assertNotIn(merge.AI_HUMAN, self.description)

    def test_interrupted_review_never_records_success(self):
        for options in ({"later": {"isDraft": True}}, {"later": {"baseRefName": "dev"}}, {"heads": ("abc", "new")}, {"bodies": ("b", "수정")}, {"comment_fails": True}):
            with self.assertRaises(review.Stop):
                self.execute({"tests": result()}, **options)
            self.assertEqual(["pending", "error"], self.events)


if __name__ == "__main__":
    unittest.main()

import contextlib
import fcntl
import io
import json
import tempfile
import threading
import unittest
import uuid
from unittest import mock

import merge
import review

PR = {"isCrossRepository": False, "state": "OPEN", "isDraft": False, "baseRefName": "main"}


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

    def test_codex_does_not_receive_application_secrets(self):
        with tempfile.TemporaryDirectory() as temp, contextlib.redirect_stdout(io.StringIO()), \
                mock.patch.dict(review.os.environ, {"DB_PASSWORD": "x", "GH_TOKEN": "x"}), \
                mock.patch.object(review.subprocess, "run") as called:
            self.assertIsNone(review.ask_codex("tests", review.Path(temp), review.Path(temp)))
        env = called.call_args.kwargs["env"]
        self.assertIn("PATH", env)
        self.assertFalse({"DB_PASSWORD", "GH_TOKEN"} & set(env))

    def test_untrusted_or_unready_pr_is_refused(self):
        review.check_pr(PR)
        for change in ({"isCrossRepository": True}, {"isDraft": True}, {"state": "MERGED"}, {"baseRefName": "dev"}):
            with self.assertRaises(review.Stop):
                review.check_pr({**PR, **change})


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

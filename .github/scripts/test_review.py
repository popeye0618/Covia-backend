import contextlib
import io
import json
import unittest
from unittest import mock

import review

PR = {"isCrossRepository": False, "state": "OPEN", "isDraft": False, "baseRefName": "main"}


def finding(severity="blocking", **changes):
    return {"severity": severity, "file": "a/B.java", "line": 3, "title": "제목",
            "scenario": "문제", "suggestion": "제안", **changes}


def result(*findings):
    return {"summary": "확인함", "findings": list(findings)}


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
        body = review.render({"security": result(finding(title="@someone <!-- x"))}, "abcdef1", "r")[1]
        self.assertNotIn("@someone", body)
        self.assertEqual(1, body.count("<!--"))

    def test_malformed_output_is_rejected(self):
        for bad in ("", "{}", '{"summary":"s"}', json.dumps(result(finding("critical"))),
                    '{"summary":"s","findings":{}}', '{"summary":"s","findings":""}',
                    json.dumps(result(finding(line="3"))), json.dumps(result(finding(title=None))),
                    json.dumps(result({"severity": "blocking"}))):
            with self.assertRaises((ValueError, KeyError, TypeError)):
                review.parse(bad)
        self.assertEqual(1, len(review.parse(json.dumps(result(finding())))["findings"]))


class SelectionTest(unittest.TestCase):
    def test_every_field_is_always_covered(self):
        self.assertEqual(["quality", "correctness", "security", "tests", "design"],
                         review.choose(["README.md"], lambda _: ""))

    def test_database_reviewer_follows_sql_not_only_packages(self):
        service = "src/main/java/com/covia/api/studysession/SessionStore.java"
        self.assertIn("database", review.choose([service], lambda _: "private final JdbcClient db;"))
        for migration in ("src/main/resources/db/migration/V16__스터디.sql", "src/main/java/db/migration/V16__A.java"):
            self.assertIn("database", review.choose([migration], lambda _: ""))
        self.assertNotIn("database", review.choose([service], lambda _: "class A {}"))
        self.assertNotIn("database", review.choose(["README.md"], lambda _: "JdbcClient"))

    def test_untrusted_or_unready_pr_is_refused(self):
        review.check_pr(PR)
        for change in ({"isCrossRepository": True}, {"isDraft": True}, {"state": "MERGED"}, {"baseRefName": "dev"}):
            with self.assertRaises(review.Stop):
                review.check_pr({**PR, **change})


class RecordingTest(unittest.TestCase):
    """댓글과 상태가 어떤 순서로 기록되는지 외부 명령을 대체해 확인한다."""

    def execute(self, results, heads=("abc", "abc"), comment_fails=False):
        self.events, heads = [], list(heads)

        def run(*args, **_):
            text = " ".join(args)
            if "/statuses/" in text:
                self.events.append(next(a for a in args if a.startswith("state=")).removeprefix("state="))
            elif args[:3] == ("gh", "pr", "view"):
                head = heads.pop(0)
                return head if "-q" in args else json.dumps(
                    {**PR, "title": "t", "body": "", "headRefOid": head, "url": "https://example.test/o/r/pull/7"})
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

    def test_interrupted_review_never_records_success(self):
        for options in ({"heads": ("abc", "new")}, {"comment_fails": True}):
            with self.assertRaises(review.Stop):
                self.execute({"tests": result()}, **options)
            self.assertEqual(["pending", "error"], self.events)


if __name__ == "__main__":
    unittest.main()

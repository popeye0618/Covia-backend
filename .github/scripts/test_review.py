import json
import unittest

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
                    json.dumps(result({"severity": "blocking"}))):
            with self.assertRaises((ValueError, KeyError, TypeError)):
                review.parse(bad)
        self.assertEqual(1, len(review.parse(json.dumps(result(finding())))["findings"]))


class SelectionTest(unittest.TestCase):
    def test_database_reviewer_follows_sql_not_only_packages(self):
        service = "src/main/java/com/covia/api/studysession/SessionStore.java"
        self.assertIn("database", review.choose([service], lambda _: "private final JdbcClient db;"))
        self.assertIn("database", review.choose(["src/main/resources/db/migration/V16__a.sql"], lambda _: ""))
        self.assertNotIn("database", review.choose([service], lambda _: "class A {}"))
        self.assertNotIn("database", review.choose(["README.md"], lambda _: "JdbcClient"))

    def test_untrusted_or_unready_pr_is_refused(self):
        review.check_pr(PR)
        for change in ({"isCrossRepository": True}, {"isDraft": True}, {"state": "MERGED"}, {"baseRefName": "dev"}):
            with self.assertRaises(review.Stop):
                review.check_pr({**PR, **change})


if __name__ == "__main__":
    unittest.main()

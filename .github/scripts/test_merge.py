import json
import unittest
from unittest import mock

import merge
import review

SHA = "abc"
REPO = "o/r"
API = "src/main/java/com/covia/api/"


class PathTest(unittest.TestCase):
    def test_only_ordinary_feature_code_is_automatic(self):
        for name in (API + "studysession/SessionService.java", API + "study/service/StudyService.java",
                     API + "question/service/QuestionService.java", "src/test/README.md",
                     "src/test/java/com/covia/api/auth/controller/AuthControllerTest.java",
                     "src/main/resources/templates/mail/study-invitation.html"):
            self.assertEqual([], merge.needs_human([{"filename": name}]), name)

    def test_auth_data_settings_and_unknown_locations_need_a_human(self):
        for name in (API + "auth/service/LoginService.java", API + "user/entity/AuthIdentity.java",
                     API + "user/service/UserLoginQueryService.java", API + "user/entity/User.java",
                     API + "user/service/UserWithdrawalService.java", API + "global/config/CorsConfig.java",
                     API + "global/RedisConfig.java", API + "study/migration/V16__Backfill.java", API + "study/entity/StudyGuest.java",
                     API + "study/service/StudyGuestSessionAccessService.java", API + "study/api/login/GuestLoginQuery.java",
                     API + "BackendApplication.java", "src/main/java/db/migration/V16__Backfill.java",
                     "src/main/resources/db/migration/V16__스터디.sql", "src/main/resources/redis/signup/verify-code.lua",
                     "src/main/resources/application.yaml", "build.gradle", "gradle.properties", "AGENTS.md",
                     ".github/scripts/merge.py", "config/checkstyle/checkstyle.xml", "Dockerfile"):
            self.assertEqual([name], merge.needs_human([{"filename": name}]), name)

    def test_moving_a_protected_file_still_needs_a_human(self):
        moved = {"filename": API + "study/A.java", "previous_filename": API + "auth/A.java"}
        self.assertEqual([API + "auth/A.java"], merge.needs_human([moved]))


class MergeTest(unittest.TestCase):
    def execute(self, ci="success", ai="success", files=(API + "study/A.java",), count=None, merge_fails=False,
                description="통과", url=f"https://github.com/{REPO}/pull/7", later=None, runs=None, old=None, **pull):
        self.calls, self.comments = [], []
        info = {"number": 7, "state": "open", "draft": False, "base": {"ref": "main"},
                "head": {"sha": SHA, "repo": {"full_name": REPO}},
                "changed_files": len(files) if count is None else count, **pull}
        pulls = [info, {**info, **(later or {})}]
        runs = [(7, ci)] if runs is None else runs

        def gh(*args, **kwargs):
            self.calls.append(args)
            path = next((a for a in args if a.startswith("repos/")), "")
            if args[:2] == ("pr", "merge"):
                if merge_fails:
                    raise RuntimeError("behind")
                return ""
            if "--input" in args:
                self.comments.append((args, json.loads(kwargs["input"])["body"]))
                return ""
            if "/actions/" in path:
                self.assertIn(f"head_sha={SHA}&event=pull_request", path)
                return json.dumps({"workflow_runs": [{"conclusion": c, "pull_requests": [{"number": n}]}
                                                     for n, c in runs]})
            if path.endswith(f"/commits/{SHA}/status"):
                return json.dumps({"statuses": [{"context": "ai-review", "state": ai, "target_url": url,
                                                 "description": description}] if ai else []})
            if path.endswith("/files"):
                return "\n".join(json.dumps({"filename": f}) for f in files)
            if path.endswith("/pulls/7"):
                return json.dumps(pulls.pop(0))
            return old or ""

        with mock.patch.object(merge, "gh", gh):
            return merge.main(REPO, SHA)

    def merged(self):
        return any(c[:2] == ("pr", "merge") for c in self.calls)

    def test_merges_the_verified_commit(self):
        self.assertEqual("머지 완료", self.execute())
        call = next(c for c in self.calls if c[:2] == ("pr", "merge"))
        self.assertEqual("7", call[2])
        self.assertIn("--rebase", call)
        self.assertNotIn("--delete-branch", call)
        self.assertEqual(SHA, call[call.index("--match-head-commit") + 1])

    def test_never_merges_without_both_results(self):
        for ci, ai in (("failure", "success"), (None, "success"), ("skipped", "success"), ("success", "failure"),
                       ("success", "pending"), ("success", "error"), ("success", "")):
            self.execute(ci=ci, ai=ai)
            self.assertFalse(self.merged(), (ci, ai))

    def test_uses_only_the_ci_run_of_the_reviewed_pull_request(self):
        self.execute(runs=[(8, "success"), (7, "failure")])
        self.assertFalse(self.merged())
        self.execute(runs=[(8, "success")])
        self.assertFalse(self.merged())
        for latest in ("failure", None):
            self.execute(runs=[(7, latest), (7, "success")])
            self.assertFalse(self.merged(), latest)
        self.execute(runs=[(8, "cancelled"), (7, "success"), (7, "failure")])
        self.assertTrue(self.merged())

    def test_never_merges_an_unsuitable_pull_request(self):
        changes = ({"state": "closed"}, {"draft": True}, {"base": {"ref": "dev"}},
                   {"head": {"sha": "new", "repo": {"full_name": REPO}}},
                   {"head": {"sha": SHA, "repo": {"full_name": "fork/r"}}}, {"head": {"sha": SHA, "repo": None}})
        for options in (*changes, *({"later": c} for c in changes), {"url": "https://github.com/x/y/pull/7"}, {"url": None}):
            self.assertEqual("대상 없음", self.execute(**options))
            self.assertFalse(self.merged(), options)

    def test_hands_protected_or_incomplete_changes_to_a_human(self):
        for options in ({"files": (API + "study/A.java", "build.gradle")}, {"count": 3001},
                        {"description": review.HUMAN}):
            self.assertEqual("사람 확인", self.execute(**options))
            self.assertFalse(self.merged())
            self.assertEqual(1, len(self.comments))
            self.assertIn(SHA[:7], self.comments[0][1])

    def test_updates_the_existing_notice(self):
        self.execute(files=("build.gradle",), old="11\n12")
        self.assertIn(f"repos/{REPO}/issues/comments/12", self.comments[0][0])

    def test_reports_a_refused_merge(self):
        with self.assertRaises(RuntimeError):
            self.execute(merge_fails=True)
        self.assertEqual(1, len(self.comments))


if __name__ == "__main__":
    unittest.main()

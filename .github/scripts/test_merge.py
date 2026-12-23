import contextlib
import io
import json
import os
import re
import unittest
from unittest import mock
from urllib.parse import unquote, urlsplit

import merge
import review

SHA = "abc"
REPO = "o/r"
API = "src/main/java/com/covia/api/"
BRANCH = "feat/화상-입장"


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
                description="통과", url=f"https://github.com/{REPO}/pull/7", later=None, runs=None, old=None,
                branch=BRANCH, remote=SHA, delete_error=None, **pull):
        """remote: 머지한 뒤 원격 브랜치의 커밋. 예외를 주면 조회가 실패하고, None이면 빈 응답이 온다."""
        self.calls, self.comments, self.lookups, self.deleted = [], [], [], []
        info = {"number": 7, "state": "open", "draft": False, "base": {"ref": "main"},
                "head": {"sha": SHA, "ref": branch, "repo": {"full_name": REPO}},
                "changed_files": len(files) if count is None else count, **pull}
        pulls = [info, {**info, **(later or {})}]
        runs = [(7, ci)] if runs is None else runs

        def gh(*args, **kwargs):
            self.calls.append(args)
            path = next((a for a in args if a.startswith("repos/")), "")
            # GitHub처럼 # 뒤를 버리고 인코딩을 푼다. 인코딩한 경로와 그대로 쓴 경로가 같은 브랜치면 같게 본다.
            target = unquote(urlsplit(path).path)
            if args[:2] == ("pr", "merge"):
                if merge_fails:
                    raise RuntimeError("behind")
                return ""
            if re.search(r"(-X|--method)[ =]?DELETE\b", " ".join(args)):
                self.deleted.append(target)
                if delete_error:
                    raise delete_error
                return ""
            if re.match(rf"repos/{REPO}/(git/|branches/|commits/(?!{SHA}/status$))", target):
                return self.look_up(args, target, branch, remote)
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

        self.shown = io.StringIO()
        # PATH를 비워 두면 대체한 gh()를 거치지 않은 호출이 실제 GitHub에 닿지 않는다.
        with mock.patch.object(merge, "gh", gh), mock.patch.dict(os.environ, {"PATH": "/nonexistent"}), \
                contextlib.redirect_stdout(self.shown), contextlib.redirect_stderr(self.shown):
            return merge.main(REPO, SHA)

    def look_up(self, args, target, branch, remote):
        """브랜치의 커밋을 알려 주는 API들. 어느 것을 써도 되고 --jq로 값을 골라도 된다."""
        self.lookups.append((target, len(self.calls)))
        commit = SHA if not self.merged() else remote
        if isinstance(commit, Exception):
            raise commit
        found = {f"repos/{REPO}/git/ref/heads/{branch}": {"object": {"sha": commit}},
                 f"repos/{REPO}/git/refs/heads/{branch}": {"object": {"sha": commit}},
                 f"repos/{REPO}/branches/{branch}": {"commit": {"sha": commit}},
                 f"repos/{REPO}/commits/{branch}": {"sha": commit}}.get(target)
        if found is None:
            raise RuntimeError(f"gh api: Not Found (HTTP 404) {target}")
        if commit is None:
            return ""
        query = next((args[i + 1] for i, a in enumerate(args) if a in ("--jq", "-q")), None)
        if query is None:
            return json.dumps(found)
        for key in query.strip().strip(".").split("."):
            found = found[key]
        return found

    def merged(self):
        return any(c[:2] == ("pr", "merge") for c in self.calls)

    def assert_merged_quietly(self, returned):
        """머지는 성공이고 PR에 실패 안내를 남기지 않는다. 머지 완료 외에 로그에 남긴 줄을 반환한다."""
        self.assertTrue(self.merged())
        self.assertTrue(returned.startswith("머지 완료"), returned)
        self.assertEqual([], self.comments)
        log = f"{self.shown.getvalue()}\n{returned.removeprefix('머지 완료')}"
        return [line for line in log.splitlines() if line.strip()]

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
        self.assertEqual(([], []), (self.lookups, self.deleted))

    def test_deletes_the_merged_branch(self):
        for branch in ("fix-1", "feat/a/b", BRANCH, "fix/이슈-#12", "feat/main"):
            with self.subTest(branch):
                self.assert_merged_quietly(self.execute(branch=branch))
                self.assertEqual([f"repos/{REPO}/git/refs/heads/{branch}"], self.deleted)
                # 머지한 뒤, 삭제하기 직전에 원격 커밋을 확인한다.
                order = [i for i, c in enumerate(self.calls, 1) if c[:2] == ("pr", "merge")]
                self.assertGreater(self.lookups[-1][1], order[0])
                self.assertEqual(len(self.calls), self.lookups[-1][1] + 1)

    def test_keeps_a_branch_with_newer_commits(self):
        log = self.assert_merged_quietly(self.execute(remote="def"))
        self.assertTrue(self.lookups)
        self.assertEqual([], self.deleted)
        self.assertEqual(1, len(log), log)

    def test_failed_branch_lookup_does_not_undo_the_merge(self):
        # 404는 이미 삭제된 것일 수 있어 남은 사실을 출력하지 않아도 된다.
        for remote, least in ((RuntimeError("gh api: Not Found (HTTP 404)"), 0),
                              (RuntimeError("gh api: 서버 오류\n다시 시도 (HTTP 502)"), 1), (None, 1)):
            with self.subTest(remote):
                log = self.assert_merged_quietly(self.execute(remote=remote))
                self.assertTrue(self.lookups)
                self.assertEqual([], self.deleted)
                self.assertIn(len(log), (least, 1), log)

    def test_failed_branch_deletion_does_not_undo_the_merge(self):
        log = self.assert_merged_quietly(self.execute(delete_error=RuntimeError("gh api: 권한 없음\nHTTP 403")))
        self.assertEqual(1, len(self.deleted))
        self.assertEqual(1, len(log), log)

    def test_never_touches_the_branch_of_an_unmerged_pull_request(self):
        for options in ({"ci": "failure"}, {"ci": None}, {"ai": "pending"}, {"ai": ""}, {"count": 3001},
                        {"files": ("build.gradle",)}, {"description": review.HUMAN}, {"draft": True},
                        {"state": "closed"}, {"later": {"state": "closed"}}):
            self.execute(**options)
            self.assertFalse(self.merged(), options)
            self.assertEqual(([], []), (self.lookups, self.deleted), options)

    def test_never_deletes_main(self):
        self.assert_merged_quietly(self.execute(branch="main"))
        self.assertEqual([], self.deleted)


if __name__ == "__main__":
    unittest.main()

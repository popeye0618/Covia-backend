import contextlib
import io
import json
import os
import re
import unittest
from unittest import mock

import merge
import review

SHA = "abc"
REPO = "o/r"
API = "src/main/java/com/covia/api/"
BRANCH = "feat/화상-입장"
# GitHub GraphQL의 updateRefs 입력 이름과 타입
REF_UPDATE = {"repositoryId": "ID", "name": "GitRefname", "beforeOid": "GitObjectID", "afterOid": "GitObjectID"}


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
                branch=BRANCH, remote=SHA, delete_fails=None, **pull):
        """remote: 머지 직후 원격 브랜치의 커밋. None이면 이미 삭제됐다. self.requests에는 브랜치에 닿은 요청이 남는다."""
        self.calls, self.comments, self.requests, self.remote = [], [], [], SHA
        info = {"number": 7, "state": "open", "draft": False,
                "base": {"ref": "main", "repo": {"node_id": "R_1"}},
                "head": {"sha": SHA, "ref": branch, "repo": {"full_name": REPO}},
                "changed_files": len(files) if count is None else count, **pull}
        pulls = [info, {**info, **(later or {})}]
        runs = [(7, ci)] if runs is None else runs

        def gh(*args, **kwargs):
            self.calls.append(args)
            path = next((a for a in args if a.startswith("repos/")), "")
            if args[:2] == ("pr", "merge"):
                if merge_fails:
                    raise RuntimeError("behind")
                self.remote = remote
                return ""
            if "graphql" in args:
                return self.update_refs(args, delete_fails)
            # 커밋 확인과 삭제가 나뉘는 REST는 쓰지 않는다.
            if "DELETE" in " ".join(args) or re.match(rf"repos/{REPO}/(git/|branches/|commits/(?!{SHA}/status$))", path):
                self.requests.append(path)
                raise RuntimeError("gh api: 브랜치에 REST를 사용함")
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

    def update_refs(self, args, fails):
        """GitHub처럼 beforeOid가 현재 커밋과 같을 때만 브랜치를 삭제한다. 변수로 넘기지 않은 값은 None으로 남는다."""
        fields = dict(args[i + 1].split("=", 1) for i, a in enumerate(args) if a in ("-f", "--raw-field"))
        query = fields.pop("query")
        self.assertRegex(query, r"^\s*mutation\b[^{]*\{\s*(\w+\s*:\s*)?updateRefs\b")
        request = {}
        for key, kind in REF_UPDATE.items():
            used = re.findall(rf"\b{key}\s*:\s*\$(\w+)", query)
            declared = len(used) == 1 and re.search(rf"\${used[0]}\s*:\s*{kind}\b", query)
            request[key] = fields.get(used[0]) if declared else None
        self.requests.append(request)
        if fails:
            raise fails
        if request["beforeOid"] != self.remote:
            raise RuntimeError("gh api: beforeOid가 현재 커밋과 다름\nupdateRefs")
        self.remote = None
        return "" if "--silent" in args else '{"data":{"updateRefs":{"clientMutationId":null}}}'

    def deletion(self, branch=BRANCH):
        return {"repositoryId": "R_1", "name": f"refs/heads/{branch}", "beforeOid": SHA, "afterOid": "0" * 40}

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
        self.assertEqual([], self.requests)

    def test_deletes_the_merged_branch_in_one_request(self):
        for branch in ("fix-1", "feat/a/b", BRANCH, "fix/이슈-#12", "feat/main"):
            with self.subTest(branch):
                self.assert_merged_quietly(self.execute(branch=branch))
                self.assertEqual([self.deletion(branch)], self.requests)
                self.assertIsNone(self.remote)

    def test_keeps_a_branch_with_newer_commits(self):
        log = self.assert_merged_quietly(self.execute(remote="def"))
        self.assertEqual([self.deletion()], self.requests)
        self.assertEqual("def", self.remote)
        self.assertEqual(1, len(log), log)

    def test_failed_branch_deletion_does_not_undo_the_merge(self):
        log = self.assert_merged_quietly(self.execute(delete_fails=RuntimeError("gh api: 권한 없음\nHTTP 403")))
        self.assertEqual([self.deletion()], self.requests)
        self.assertEqual(1, len(log), log)
        # 이미 삭제됐으면 남은 것이 없으므로 출력하지 않아도 된다.
        log = self.assert_merged_quietly(self.execute(remote=None))
        self.assertEqual([self.deletion()], self.requests)
        self.assertLessEqual(len(log), 1, log)

    def test_never_touches_the_branch_of_an_unmerged_pull_request(self):
        for options in ({"ci": "failure"}, {"ci": None}, {"ai": "pending"}, {"ai": ""}, {"count": 3001},
                        {"files": ("build.gradle",)}, {"description": review.HUMAN}, {"draft": True},
                        {"state": "closed"}, {"later": {"state": "closed"}}):
            self.execute(**options)
            self.assertFalse(self.merged(), options)
            self.assertEqual([], self.requests, options)

    def test_never_deletes_main(self):
        self.assert_merged_quietly(self.execute(branch="main"))
        self.assertEqual([], self.requests)


if __name__ == "__main__":
    unittest.main()

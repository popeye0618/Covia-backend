import contextlib
import functools
import io
import json
import os
import re
import time
import unittest
from unittest import mock

import merge
import review
from test_review import GUIDANCE, sends_input

SHA = "abc"
REPO = "o/r"
API = "src/main/java/com/covia/api/"
BRANCH = "feat/화상-입장"
REVIEWED, REVIEWED_KST = "2026-12-23T03:50:35Z", "2026-12-23 12:50:35"  # AI 검증이 끝난 시각
BOT = "github-actions[bot]"
# GitHub GraphQL의 updateRefs 입력 이름과 타입
REF_UPDATE = {"repositoryId": "ID", "name": "GitRefname", "beforeOid": "GitObjectID", "afterOid": "GitObjectID"}


def existing(number, body, login=BOT):
    return {"id": number, "body": body, "user": {"login": login}}


class PathTest(unittest.TestCase):
    def test_only_ordinary_feature_code_is_automatic(self):
        for name in (API + "studysession/SessionService.java", API + "study/service/StudyService.java",
                     API + "question/service/QuestionService.java", "src/test/README.md", ".env.example",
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
                     ".github/scripts/merge.py", "config/checkstyle/checkstyle.xml", "Dockerfile",
                     ".env", ".env.production", ".env.example.local", ".env.example\n", "deploy/.env.example"):
            self.assertEqual([name], merge.needs_human([{"filename": name}]), name)

    def test_moving_a_protected_file_still_needs_a_human(self):
        moved = {"filename": API + "study/A.java", "previous_filename": API + "auth/A.java"}
        self.assertEqual([API + "auth/A.java"], merge.needs_human([moved]))


class MergeTest(unittest.TestCase):
    def execute(self, ci="success", ai="success", files=(API + "study/A.java",), count=None, merge_fails=False,
                description="통과", url=f"https://github.com/{REPO}/pull/7", later=None, runs=None, old=(),
                branch=BRANCH, remote=SHA, delete_fails=None, stuck=False, post_fails=False,
                reviewed=REVIEWED, **pull):
        """remote: 머지 직후 원격 브랜치의 커밋. None이면 이미 삭제됐다. self.requests에는 브랜치에 닿은 요청이 남는다.
        old: PR에 이미 있는 댓글. stuck: 댓글을 지우지 못한다. post_fails: 댓글을 쓰지 못한다. self.left에는 끝난 뒤의 댓글이 남는다.
        reviewed: AI 검증 상태를 기록한 시각."""
        self.calls, self.comments, self.requests, self.remote = [], [], [], SHA
        self.left, self.deleted = list(old), []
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
            if f"repos/{REPO}/issues/" in path:
                return self.issue_comments(args, path, kwargs.get("input"), stuck, post_fails)
            # 커밋 확인과 삭제가 나뉘는 REST는 쓰지 않는다.
            if "DELETE" in " ".join(args) or re.match(rf"repos/{REPO}/(git/|branches/|commits/(?!{SHA}/status$))", path):
                self.requests.append(path)
                raise RuntimeError("gh api: 브랜치에 REST를 사용함")
            if "/actions/" in path:
                self.assertIn(f"head_sha={SHA}&event=pull_request", path)
                return json.dumps({"workflow_runs": [{"conclusion": c, "pull_requests": [{"number": n}]}
                                                     for n, c in runs]})
            if path.endswith(f"/commits/{SHA}/status"):
                return json.dumps({"statuses": [{"context": "ai-review", "state": ai, "target_url": url,
                                                 "description": description, "created_at": reviewed,
                                                 "updated_at": "2020-01-01T00:00:00Z"}] if ai else []})
            if path.endswith("/files"):
                return "\n".join(json.dumps({"filename": f}) for f in files)
            if path.endswith("/pulls/7"):
                return json.dumps(pulls.pop(0))
            raise AssertionError(args)

        self.shown = io.StringIO()
        # PATH를 비워 두면 대체한 gh()를 거치지 않은 호출이 실제 GitHub에 닿지 않는다.
        with mock.patch.object(merge, "gh", gh), mock.patch.dict(os.environ, {"PATH": "/nonexistent"}), \
                contextlib.redirect_stdout(self.shown), contextlib.redirect_stderr(self.shown):
            return merge.main(REPO, SHA)

    def issue_comments(self, args, path, text, stuck, post_fails):
        """GitHub의 댓글 API. 목록은 모든 댓글에서 --jq가 고른 필드를 한 줄에 하나씩 준다. 지울 댓글은 Python에서 고른다."""
        if "DELETE" in args:
            self.assertRegex(path, rf"^repos/{REPO}/issues/comments/\d+$")
            self.deleted.append((int(path.rsplit("/", 1)[1]), len(self.comments)))
            if stuck:
                raise RuntimeError("gh api: 댓글을 지우지 못함")
            self.left = [c for c in self.left if c["id"] != self.deleted[-1][0]]
            return ""
        if sends_input(args):  # 아니면 목록을 조회한다.
            self.assertEqual(f"repos/{REPO}/issues/7/comments", path, "수정하면 알림이 가지 않는다")
            if post_fails:
                raise RuntimeError("gh api: 댓글을 쓰지 못함")
            body = json.loads(text)["body"]
            self.comments.append((args, body))
            self.left.append(existing(max([98, *(c["id"] for c in self.left)]) + 1, body))
            return "" if "--silent" in args else json.dumps(self.left[-1])
        self.assertEqual(f"repos/{REPO}/issues/7/comments", path, "다른 PR의 댓글까지 조회함")
        self.assertIn("--paginate", args)
        fields = re.fullmatch(r"\.\[\]\s*\|\s*\{(.+)\}", args[args.index("--jq") + 1])
        self.assertTrue(fields, "댓글을 --jq에서 고름")
        paths = dict(re.fullmatch(r"\s*(\w+)(?:\s*:\s*\.([\w.]+))?\s*", f).groups() for f in fields[1].split(","))
        return "\n".join(json.dumps({name: functools.reduce(dict.get, (path or name).split("."), c)
                                     for name, path in paths.items()}) for c in self.left)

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

    def assert_notice(self, title, *words):
        """댓글 하나에 결과와 이유, 기준 커밋을 쓰고 무엇을 하라고 안내하지 않는다. 댓글 본문을 반환한다."""
        self.assertEqual(1, len(self.comments))
        body = self.comments[0][1]
        self.assertEqual([merge.MARKER, f"## {title}"], [line for line in body.splitlines() if line][:2])
        self.assertEqual(f"기준 커밋 `{SHA[:7]}` · AI 검증 {REVIEWED_KST}", body.splitlines()[-1])
        for word in words:
            self.assertIn(word, body)
        self.assertNotRegex(body, GUIDANCE)
        return body

    def test_hands_protected_or_incomplete_changes_to_a_human(self):
        files = (API + "study/A.java", "build.gradle")
        for options, words in (({"files": files}, ["`build.gradle`"]), ({"count": 3001}, ["모두 확인하지 못"]),
                               ({"files": files, "description": review.HUMAN}, ["수동 머지 사유는 AI 검증 댓글에 있습니다."])):
            with self.subTest(options):
                self.assertEqual("사람 확인", self.execute(**options))
                self.assertFalse(self.merged())
                body = self.assert_notice("검증 통과 · 수동 머지 대상", *words)
                self.assertEqual("description" not in options and "files" in options, "build.gradle" in body)
                self.assertNotIn(files[0], body)

    def test_replaces_previous_notices_with_a_new_comment(self):
        """새 댓글만 알림이 간다. 다른 사람과 다른 봇 기능의 댓글은 지우지 않는다."""
        self.execute(files=("build.gradle",))
        same = self.comments[0][1]
        others = [existing(13, same, "someone"), existing(14, "다른 안내"), existing(15, f"인용: {merge.MARKER}")]
        old = [existing(11, same.replace(SHA, "def")), existing(12, f"{merge.MARKER}\n다른 결과\n\n기준 커밋 `{SHA}`"), *others]
        self.assertEqual("사람 확인", self.execute(files=("build.gradle",), old=old))
        self.assertEqual([same], [body for _, body in self.comments])
        self.assertEqual([*others, existing(99, same)], self.left)
        self.assertEqual([(11, 1), (12, 1)], sorted(self.deleted), "새 댓글을 만들기 전에 지움")

    def test_long_file_list_is_counted(self):
        files = [f"config/{n:02}.xml" for n in range(65)]
        self.execute(files=files)
        body = self.assert_notice("검증 통과 · 수동 머지 대상")
        self.assertEqual(50, sum(name in body for name in files))
        self.assertRegex(body, r"(?<!\d)15개")

    def test_same_notice_for_the_same_commit_is_not_repeated(self):
        for options in ({"files": ("build.gradle",)}, {"description": review.HUMAN}, {"count": 3001}, {"merge_fails": True}):
            with self.subTest(options):
                for old in ([], None):
                    expected = self.assertRaisesRegex(RuntimeError, "behind") if "merge_fails" in options else contextlib.nullcontext()
                    with expected:
                        self.assertEqual("사람 확인", self.execute(**options, old=self.left if old is None else old))
                self.assertEqual(([], [], 1), (self.comments, self.deleted, len(self.left)))
                # 같은 커밋을 다시 검증한 결과는 새 댓글로 알린다.
                first = self.left[0]
                with self.assertRaisesRegex(RuntimeError, "behind") if "merge_fails" in options else contextlib.nullcontext():
                    self.execute(**options, old=[first], reviewed="2026-12-23T03:50:36Z")
                self.assertEqual([first["body"].replace(REVIEWED_KST, "2026-12-23 12:50:36")], [body for _, body in self.comments])
                self.assertEqual([(first["id"], 1)], self.deleted)
                self.assertEqual(1, len(self.left))

    def test_review_time_is_shown_in_korean_time_on_any_computer(self):
        self.addCleanup(time.tzset)
        for zone in ("UTC0", "KST-9", "PST8PDT,M3.2.0,M11.1.0"):
            with mock.patch.dict(os.environ, {"TZ": zone}):
                time.tzset()
                for reviewed, shown in ((REVIEWED, REVIEWED_KST), ("2026-07-01T14:59:59Z", "2026-07-01 23:59:59"),
                                        ("2026-12-31T15:00:00Z", "2027-01-01 00:00:00")):
                    with self.subTest(zone, reviewed=reviewed):
                        self.execute(files=("build.gradle",), reviewed=reviewed)
                        self.assertTrue(self.comments[0][1].endswith(f" · AI 검증 {shown}"), self.comments[0][1])

    def test_rerun_deletes_notices_left_by_a_failed_deletion(self):
        self.execute(files=("build.gradle",))
        same, other = existing(12, self.comments[0][1]), existing(13, "다른 안내")
        for old in ([existing(11, f"{merge.MARKER}\n이전"), same, other], [same, other, existing(14, f"{merge.MARKER}\n이전")]):
            self.execute(files=("build.gradle",), old=old)
            self.assertEqual([], self.comments)
            self.assertEqual([same, other], self.left)

    def test_file_name_is_shown_as_it_is(self):
        self.assertEqual("- `docs/Q&A <1>.md`", merge.file_list(["docs/Q&A <1>.md"]))

    def test_file_name_cannot_leave_its_code_span(self):
        for name in ("a`[글](https://x.test)`b.xml", "`a.xml", "a``b`c.xml"):
            with self.subTest(name):
                line = next(item for item in merge.file_list([name]).splitlines() if item.startswith("- "))
                self.assertRegex(line, r"^- (`+)(?!`)(?:(?!\1).)+(?<!`)\1$")

    def test_previous_notice_stays_when_the_new_one_cannot_be_written(self):
        old = [existing(11, f"{merge.MARKER}\n이전")]
        with self.assertRaisesRegex(RuntimeError, "쓰지 못함"):
            self.execute(files=("build.gradle",), old=old, post_fails=True)
        self.assertEqual((old, []), (self.left, self.deleted))

    def test_undeletable_notice_does_not_change_the_result(self):
        old = [existing(11, f"{merge.MARKER}\n이전"), existing(12, f"{merge.MARKER}\n이전")]
        self.assertEqual("사람 확인", self.execute(files=("build.gradle",), old=old, stuck=True))
        self.assertEqual({11, 12}, {number for number, _ in self.deleted})
        self.assertEqual(1, len(self.comments))
        self.assertTrue(self.shown.getvalue().strip())
        with self.assertRaisesRegex(RuntimeError, "behind"):
            self.execute(merge_fails=True, old=old, stuck=True)

    def test_reports_a_refused_merge(self):
        with self.assertRaises(RuntimeError):
            self.execute(merge_fails=True)
        self.assert_notice("검증 통과 · 자동 머지 실패", "main", "충돌", "로그")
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

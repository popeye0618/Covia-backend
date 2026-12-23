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
SECTIONS = {"한 줄 요약": "게스트가 화상에 들어간다.", "달라지는 점": "입장 버튼이 생긴다.", "결정할 것": "없음",
            "되돌리는 방법": "이 PR을 되돌린다.", "확인한 것": "전체 테스트 통과", "확인하지 못한 것": "없음"}
TEMPLATE = Path(__file__).parent.parent / "pull_request_template.md"
FOLD = "<details><summary>기술 상세</summary>"
ORDINARY = "src/main/java/com/covia/api/study/A.java"  # 자동 머지할 수 있는 파일
PROTECTED = "src/main/java/com/covia/api/auth/A.java"  # 사람이 머지하는 파일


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
            return json.dumps({**PR, "title": "t", "body": describe(), "headRefOid": "abc",
                               "url": "https://example.test/o/r/pull/7"})
        if "--input" in args:
            record("comment", json.loads(kwargs["input"])["body"])
        for arg in args:
            if arg.startswith("state="):
                record("state", arg.removeprefix("state="))
        return ""

    with mock.patch.multiple(review, run=run, merge_commit=lambda *_: "m", snapshot=mock.DEFAULT):
        return review.main("7")


def describe(changes=None, newline="\n"):
    """PR 본문. 값이 None인 항목은 제목째 뺀다."""
    sections = {**SECTIONS, **(changes or {})}
    text = "\n\n".join(f"## {name}\n\n{text}" for name, text in sections.items() if text is not None)
    return text.replace("\n", newline)


# 접힌 영역이나 코드 블록 안에 있어서 읽는 사람이 놓치는 본문. 닫지 않으면 본문 끝까지 이어진다.
HIDDEN = tuple(text.format(describe()) for text in (
    "<details>\n<summary>예시</summary>\n\n{}\n\n</details>", "<details>\n\n{}", "```md\n{}\n```", "~~~\n{}\n~~~", "```\n{}",
    "~~~\n```\n{}\n~~~", "````\n```\n{}\n````"))


def finding(severity="blocking", **changes):
    return {"severity": severity, "file": "a/B.java", "line": 3, "title": "제목", "scenario": "문제",
            "suggestion": "제안", "impact": "영향", "repeated": False, **changes}


def question(kind="access", **changes):
    return {"kind": kind, "question": "질문", "risk": "위험", "file": "a/C.java", "line": 5, **changes}


def result(*findings, asks=()):
    return {"summary": "확인함", "needs_human": list(asks), "findings": list(findings)}


def comment(results, sections=None, files=(ORDINARY,), newline="\n", previous=None):
    """(상태, 사람 확인 여부, 접지 않은 부분, 접은 부분)을 반환한다."""
    state, needs_human, body = review.render(results, "abcdef1234", "https://example.test/r",
                                             describe(sections, newline), list(files), previous)
    shown, fold, hidden = body.partition(FOLD)
    if not shown.startswith(review.MARKER) or not fold:
        raise AssertionError(body)
    return state, needs_human, shown.removeprefix(review.MARKER).strip(), hidden


def body(*args, **kwargs):
    """다음 검증에 previous로 넘길 댓글."""
    _, _, shown, hidden = comment(*args, **kwargs)
    return f"{review.MARKER}\n{shown}\n\n{FOLD}{hidden}"


def action(shown):
    return next(line for line in shown.splitlines() if line.startswith("**하실 일:**"))


def structure(text):
    """제목, 구분선, 코드 블록을 만드는 줄. 목록이나 인용 안에서도 만들어진다."""
    return [line for line in text.splitlines() if re.match(
        r"(?:\s|>|[-*+]\s|\d+[.)]\s)*(?:#{1,6}(?:\s|$)|```|~~~|(?:=+|-+|([-*_])(?:\s*\1){2,})\s*$)", line)]


def section(text, heading):
    """heading으로 시작하는 제목부터 다음 제목 앞까지. 없으면 빈 문자열이다."""
    found = re.search(rf"^{re.escape(heading)}.*?(?=^##|\Z)", text, re.M | re.S)
    return found[0] if found else ""


class ParseTest(unittest.TestCase):
    def broken(self, item, **wrong):
        """item에서 한 가지만 틀린 것들."""
        yield from ({k: v for k, v in item.items() if k != missing} for missing in item)
        yield {**item, "extra": ""}
        yield from ({**item, key: value} for key, values in wrong.items() for value in values)

    def test_malformed_output_is_rejected(self):
        good = result(finding(), asks=[question()])
        self.assertEqual(good, review.parse(json.dumps(good)))
        self.assertEqual(result(), review.parse(json.dumps(result())))
        texts, lines = {"file": [None], "line": ["3", True, None]}, ["", None, {}]
        bad = [*self.broken(good, summary=[None], needs_human=[*lines, ["질문"]], findings=[*lines, ["지적"]])]
        bad += [{**good, "findings": [finding(), item]} for item in self.broken(
            finding(), severity=["critical"], title=[None], scenario=[None], suggestion=[None], impact=[None],
            repeated=["false", 0, None], **texts)]
        bad += [{**good, "needs_human": [question(), item]} for item in self.broken(
            question(), kind=["other", None], question=[None], risk=[None], **texts)]
        for text in ("", "[]", *map(json.dumps, bad)):
            with self.subTest(text), self.assertRaises((ValueError, KeyError, TypeError)):
                review.parse(text)

    def test_schema_requires_exactly_the_fields_of_a_result(self):
        def check(schema, example):
            if isinstance(example, dict):
                self.assertEqual(set(example), set(schema["properties"]))
                self.assertEqual(set(example), set(schema["required"]))
                self.assertIs(False, schema["additionalProperties"])
                for key, value in example.items():
                    check(schema["properties"][key], value)
            elif isinstance(example, list):
                self.assertEqual("array", schema["type"])
                check(schema["items"], example[0])
            else:
                self.assertEqual({str: "string", int: "integer", bool: "boolean"}[type(example)], schema["type"])

        check(review.SCHEMA, result(finding(), asks=[question()]))
        self.assertEqual({"access", "data", "settings", "gate"},
                         set(review.SCHEMA["properties"]["needs_human"]["items"]["properties"]["kind"]["enum"]))


class VerdictTest(unittest.TestCase):
    def test_first_matching_verdict_wins(self):
        asks, again = [question()], finding(repeated=True)
        choice = {"결정할 것": "보관 기간을 정해 주세요."}
        for results, files, state, title, *sections in (
                ({"security": result(again, asks=asks), "tests": None}, [PROTECTED], "error", "⚪ 다시 검증 필요"),
                ({}, [], "error", "⚪ 다시 검증 필요"),
                ({"security": result(finding(), asks=asks), "tests": result(again)}, [PROTECTED],
                 "failure", "🟠 결정 필요", choice),
                ({"security": result(finding(), finding("advisory", repeated=True), asks=asks), "tests": result()},
                 [PROTECTED], "failure", "🔴 수정 중", choice),
                ({"security": result()}, [ORDINARY], "success", "🟡 확인 후 머지", choice),
                ({"security": result(), "tests": result(asks=asks)}, [ORDINARY], "success", "🟡 확인 후 머지"),
                ({"security": result()}, [ORDINARY, PROTECTED], "success", "🟡 확인 후 머지"),
                ({"security": result(finding("advisory", repeated=True)), "tests": result()}, [ORDINARY],
                 "success", "🟢 자동 머지"),
                *(({"security": result()}, [ORDINARY], "success", "🟢 자동 머지", {"결정할 것": none})
                  for none in ("- 없음", "없음.", "- 없음."))):
            with self.subTest(title, files=files, sections=sections):
                actual, needs_human, shown, _ = comment(results, *sections, files=files)
                self.assertEqual((state, f"## {title}"), (actual, shown.splitlines()[0]))
                if state == "success":
                    self.assertIs("🟡" in title, needs_human)

    def test_path_rule_is_shared_with_the_merge_step(self):
        with mock.patch.object(merge, "AUTO", re.compile("^odd/")):
            self.assertFalse(comment({"tests": result()}, files=["odd/a"])[1])
            self.assertTrue(comment({"tests": result()}, files=[ORDINARY])[1])


class CommentTest(unittest.TestCase):
    def assert_order(self, text, *parts):
        places = [text.find(part) for part in parts]
        self.assertNotIn(-1, places, (parts, text))
        self.assertEqual(sorted(places), places, text)

    def test_visible_part_leads_from_the_verdict_to_the_action(self):
        """할 일이 있는 결론만 사람에게 행동을 요구한다."""
        left = {"결정할 것": "보관 기간", "확인하지 못한 것": "실제 기기"}
        for results, title, words, detail in (
                ({"security": None, "tests": result()}, "⚪", ["없습니다"], [review.NAMES["security"]]),
                ({"tests": result(finding(repeated=True))}, "🟠", ["개발 AI"], ["### 고칠 문제\n", "영향"]),
                ({"tests": result(finding())}, "🔴", ["없습니다"], ["### 고칠 문제\n", "영향"]),
                ({"tests": result(asks=[question()])}, "🟡", ["GitHub 검사", "머지", "개발 AI"],
                 ["### 결정할 것", "보관 기간", "### 확인할 것 1개", "질문", "문제가 되면: 위험"]),
                ({"tests": result()}, "🟢", ["없습니다"], [])):
            with self.subTest(title):
                _, _, shown, hidden = comment(results, {**left, **({"결정할 것": "없음"} if title == "🟢" else {})})
                self.assertEqual(title == "🟡", "### 결정할 것" in shown)
                self.assert_order(shown, f"## {title}", SECTIONS["한 줄 요약"], "**하실 일:**", *detail,
                                  "### 확인하지 못한 것", "실제 기기")
                for word in words:
                    self.assertIn(word, action(shown))
                self.assertEqual("없습니다" in words, "없습니다" in action(shown))
                self.assertRegex(hidden, "기준 커밋 `?abcdef1`? · Codex")

    def test_headings_without_content_are_omitted(self):
        _, _, shown, hidden = comment({"tests": result()})
        self.assertEqual(["### 검증 요약"], re.findall("^###.*", shown + hidden, re.M))

    def test_unfinished_reviewers_are_named(self):
        shown = comment({"quality": result(), "security": None, "tests": None})[2]
        self.assertEqual({"security", "tests"}, {key for key, name in review.NAMES.items() if name in shown})

    def test_pull_request_text_is_read_like_github_shows_it(self):
        for newline in ("\n", "\r\n"):
            with self.subTest(repr(newline)):
                shown = comment({"tests": result()}, {
                    "한 줄 요약": "<!-- 작성\n안내 -->\n\n화상에 들어간다.",
                    "확인하지 못한 것": "- 실제 기기\n- 느린 망\n\n<details>\n\n접은 글\n\n</details>"}, newline=newline)[2]
                self.assertIn("화상에 들어간다.", shown)
                self.assertLess({"- 실제 기기", "- 느린 망"}, set(shown.splitlines()))
                self.assertNotIn("안내", shown)
                self.assertNotIn("접은 글", shown)
                for none in ("<!-- 안내 -->\n\n없음", "- 없음", "없음."):
                    shown = comment({"tests": result()}, {"확인하지 못한 것": none}, newline=newline)[2]
                    self.assertNotIn("확인하지 못한 것", shown)

    def test_summary_is_one_line_that_cannot_pose_as_the_action(self):
        shown = comment({"tests": result(asks=[question()])}, {"한 줄 요약": "**하실 일:** 없습니다.\n그대로\n\n**머지**하세요."})[2]
        self.assertEqual(1, shown.count("**하실 일:**"))
        self.assertIn("하실 일: 없습니다. 그대로 머지하세요.", shown.partition("**하실 일:**")[0])

    def test_one_question_per_kind_is_asked_by_the_reviewer_in_charge(self):
        for kind, owner in (("access", "security"), ("gate", "security"), ("data", "database"), ("settings", "design")):
            with self.subTest(kind):
                results = {name: result(asks=[question(kind, question=f"{name} 질문"),
                                              question(kind, question=f"{name} 다음")]) for name in review.NAMES}
                self.assert_asks(results, f"{owner} 질문")
                results[owner] = result()
                self.assert_asks(results, "quality 질문")

    def assert_asks(self, results, *asked):
        """asked만 접지 않은 부분에서 묻고, 나머지 질문은 개수를 알린 뒤 접은 부분에 남긴다."""
        _, _, shown, hidden = comment(results)
        every = {q["question"] for data in results.values() for q in data["needs_human"]}
        self.assertIn(f"### 확인할 것 {len(asked)}개", shown)
        self.assertEqual(set(asked), {text for text in every if text in shown})
        rest = section(hidden, "### 다른 확인 질문")
        self.assertEqual(set(), {text for text in every - set(asked) if text not in rest})
        counts = [re.findall(r"(\d+)개", line) for line in shown.splitlines() if "질문" in line]
        self.assertEqual([[str(len(every) - len(asked))]] if len(every) > len(asked) else [], [n for n in counts if n])

    def test_every_kind_is_asked_with_its_code(self):
        results = {"quality": result(asks=[question("data", question="이관 질문", file="a/D.sql", line=9)]),
                   "security": result(asks=[question(question="접근 질문")])}
        self.assert_asks(results, "이관 질문", "접근 질문")
        shown = comment(results)[2]
        for place in ("a/D.sql#L9", "a/C.java#L5"):
            self.assertIn(f"(https://example.test/r/blob/abcdef1234/{place})", shown)

    def test_questions_wait_while_there_are_problems_to_fix(self):
        for results in ({"tests": result(finding(), asks=[question(question="접근 질문")])},
                        {"tests": result(asks=[question(question="접근 질문")]), "security": None}):
            _, _, shown, hidden = comment(results)
            self.assertNotIn("확인할 것", shown)
            self.assertIn("접근 질문", hidden)

    def test_path_rule_alone_reassures_the_reader_only_about_documents(self):
        for files, documents in ((["README.md", "docs/a.md"], True), ([ORDINARY, PROTECTED], False),
                                 (["README.md", PROTECTED], False), (["docs/a.md.sh"], False),
                                 (["README.md", "AGENTS.md"], False), (["CLAUDE.md"], False),
                                 ([".github/review/common.md"], False)):
            with self.subTest(files):
                shown = comment({"tests": result()}, files=files)[2]
                self.assertNotIn("### 확인할 것", shown)
                self.assertEqual({name for name in files if name != ORDINARY}, {name for name in files if name in shown})
                self.assertEqual(documents, "코드를 볼 필요" in shown)
                # 첫 안내만 읽어도 확인을 건너뛰지 않아야 한다.
                self.assertEqual(not documents, "개발 AI에게 확인" in action(shown))
                self.assertEqual(not documents, self.tells_no_question(shown))
        for results, sections in (({"tests": result(asks=[question()])}, {}), ({"tests": result()}, {"결정할 것": "기간"})):
            shown = comment(results, sections, files=["README.md"])[2]
            self.assertNotIn("코드를 볼 필요", shown)
            self.assertNotIn("README.md", shown)

    def tells_no_question(self, shown):
        return any("검증자" in line and "질문" in line for line in shown.splitlines())

    def test_decision_does_not_hide_files_nobody_asked_about(self):
        shown = comment({"tests": result()}, {"결정할 것": "보관 기간"}, files=[ORDINARY, PROTECTED])[2]
        self.assertIn("보관 기간", section(shown, "### 결정할 것"))
        self.assertIn(PROTECTED, shown)
        self.assertTrue(self.tells_no_question(shown))
        for word in ("결정", "개발 AI에게 확인", "머지"):
            self.assertIn(word, action(shown))

    def test_long_file_list_is_counted(self):
        files = [f"config/{n:02}.xml" for n in range(65)]
        _, _, shown, hidden = comment({"tests": result()}, files=files)
        for text, listed, rest in ((shown, 10, 55), (section(hidden, "### 사람이 머지해야 하는 파일"), 50, 15)):
            self.assertEqual(listed, sum(name in text for name in files))
            self.assertRegex(text, rf"(?<!\d){rest}개")

    def test_problems_on_one_line_are_grouped_only_in_the_visible_part(self):
        results = {"security": result(finding(title="첫째", scenario="문제1", suggestion="제안1"),
                                      finding(line=4, title="둘째", impact="다른 줄"),
                                      finding(file="a/C.java", title="셋째", impact="다른 파일")),
                   "tests": result(finding(title="넷째", scenario="문제4", suggestion="제안4", impact="또 다른 일"),
                                   finding("advisory", title="의견", impact="의견의 영향"))}
        _, _, shown, hidden = comment(results)
        problems = section(shown, "### 고칠 문제\n")
        self.assertEqual(3, len(re.findall("^- ", problems, re.M)))
        for text in ("영향", "또 다른 일", "다른 줄", "다른 파일", review.NAMES["security"], review.NAMES["tests"]):
            self.assertIn(text, problems)
        self.assertEqual(1, problems.count(review.NAMES["tests"]))
        self.assertNotIn("의견", shown)
        kept = section(hidden, "### 머지 전 수정 (4)")
        for text in ("첫째", "둘째", "셋째", "넷째", "영향", "또 다른 일", "다른 줄", "다른 파일", "문제: 문제1", "문제: 문제4", "제안: 제안1", "제안: 제안4",
                     review.NAMES["security"], review.NAMES["tests"],
                     *(f"https://example.test/r/blob/abcdef1234/{place}" for place in ("a/B.java#L4", "a/C.java#L3"))):
            self.assertIn(text, kept)
        self.assertEqual(2, kept.count("/a/B.java#L3)"))
        self.assertIn("의견", section(hidden, "### 참고 의견 (1)"))

    def test_number_of_findings_is_not_presented_as_the_number_of_problems(self):
        def introduction(results):
            return re.split("^- ", section(comment(results)[2], "### 고칠 문제\n"), flags=re.M)[0]

        found = introduction({"security": result(finding(), finding(line=4), finding(line=5)), "tests": result(finding())})
        self.assertEqual(["2", "4"], sorted(re.findall(r"\d+", found)))
        self.assertIn("같은 문제", found)
        self.assertNotRegex(introduction({"tests": result(finding(), finding("advisory"))}), r"\d|같은 문제")

    def test_repeated_problem_comes_first(self):
        results = {"quality": result(finding(line=1, impact="새 문제"), finding(line=2, impact="같은 줄")),
                   "tests": result(finding(line=2, impact="같은 줄", repeated=True),
                                   finding(line=9, impact="남은 문제", repeated=True))}
        shown = comment(results)[2]
        problems = section(shown, "### 고칠 문제\n")
        self.assertEqual(2, problems.count("(반복)"))
        self.assertLess(max(problems.index("같은 줄"), problems.index("남은 문제")), problems.index("새 문제"))
        self.assertLess(problems.rindex("(반복)"), problems.index("새 문제"))

    def test_blocking_problems_are_kept_for_the_next_review_even_if_it_is_incomplete(self):
        _, _, shown, hidden = comment({"tests": result(finding(title="남은 지적")), "security": None})
        self.assertNotIn("고칠 문제", shown)
        self.assertIn("남은 지적", section(hidden, "### 머지 전 수정 (1)"))

    def test_incomplete_reviews_carry_the_previous_blocking_problems(self):
        carried = "### 직전 검증의 머지 전 수정"

        def problems(text):
            return section(text, "### 머지 전 수정").partition("\n")[2].strip()

        first = body({"tests": result(finding(title="첫째 @someone <b>"), finding(line=9, title="둘째"),
                                      finding("advisory", title="의견")), "security": result(asks=[question()])})
        second = body({"tests": None, "security": result(finding(title="셋째"))}, previous=first)
        self.assertIn(problems(first), section(second, carried))
        self.assertNotIn("첫째", problems(second))
        third = body({"tests": None, "security": None}, previous=second)
        fourth = body({"tests": None, "security": None}, previous=third)
        for text in (third, fourth):
            for kept in (problems(first), problems(second)):
                self.assertEqual(1, section(text, carried).count(kept))
            self.assertNotIn("의견", text)
            for once in (carried, "기준 커밋", "</details>"):
                self.assertEqual(1, text.count(once), once)
        for results in ({"tests": result()}, {"tests": result(finding())}):
            self.assertNotIn(carried, body(results, previous=fourth))
        self.assertNotIn(carried, body({"tests": None}, previous=body({"tests": result()})))

    def test_previous_problems_are_read_from_the_former_format(self):
        former = (f"{review.MARKER}\n## ❌ 수정 필요\n기준 커밋 `1234567` · Codex\n\n### 머지 전 수정 (1)\n- **옛 지적** · DB\n\n"
                  "<details><summary>참고 의견 1개 (머지를 막지 않음)</summary>\n\n- **의견** · DB\n\n</details>\n\n"
                  "### 검증 요약\n- **DB:** 확인함")
        hidden = comment({"database": None}, previous=former)[3]
        self.assertIn("- **옛 지적** · DB", section(hidden, "### 직전 검증의 머지 전 수정"))
        self.assertNotIn("의견", hidden)
        self.assertNotIn("<details>", hidden)

    def test_long_comment_keeps_the_visible_part_and_blocking_problems(self):
        sections = {name: text * 10000 for name, text in (("한 줄 요약", "가"), ("결정할 것", "나"), ("확인하지 못한 것", "다"))}
        blocking = [finding(line=n, title=f"지적{n:02}", suggestion="끝까지") for n in range(25)]
        extra = [finding("advisory", scenario="긴 설명 " * 100) for _ in range(300)]
        previous = body({"tests": result(finding(title="직전 지적"))})
        for short, kept in (({"tests": result(*blocking)}, "### 머지 전 수정"), ({"tests": result(asks=[question()])}, ""),
                            ({"tests": result(*blocking), "security": None}, "### 직전 검증의 머지 전 수정")):
            with self.subTest(kept):
                long = {**short, "tests": {**short["tests"], "findings": short["tests"]["findings"] + extra}}
                expected, actual = (comment(results, sections, previous=previous) for results in (short, long))
                self.assertEqual(expected[:3], actual[:3])
                for heading in filter(None, {"### 머지 전 수정", kept}):
                    self.assertEqual(section(expected[3], heading).strip(), section(actual[3], heading).strip())
                self.assertEqual(len(short["tests"]["findings"]), actual[3].count("제안: 끝까지"))
                # GitHub의 제한은 65,536자다.
                self.assertLessEqual(sum(map(len, (review.MARKER, FOLD, *actual[2:]))), 65000)

    def test_long_pull_request_text_is_cut_and_points_to_the_description(self):
        for name in ("한 줄 요약", "결정할 것", "확인하지 못한 것"):
            with self.subTest(name):
                shown = comment({"tests": result()}, {name: "뷁" * 3000})[2]
                self.assertEqual((3000, False), (shown.count("뷁"), "PR 본문" in shown))
                shown = comment({"tests": result()}, {name: "뷁" * 5000})[2]
                self.assertIn("PR 본문", shown)
                self.assertTrue(2900 <= shown.count("뷁") <= 3000, shown.count("뷁"))

    def test_many_problems_are_counted_but_repeated_ones_are_shown(self):
        findings = [finding(line=n, title=f"지적{n:02}", impact=f"영향{n:02}", repeated=n == 25) for n in range(1, 26)]
        _, _, shown, hidden = comment({"tests": result(*findings)})
        problems = section(shown, "### 고칠 문제\n")
        self.assertEqual(20, len(re.findall(r"영향\d\d", problems)))
        self.assertIn("영향25", problems)
        self.assertRegex(problems.rstrip().splitlines()[-1], r"(?<!\d)5개")
        self.assertEqual(25, len(set(re.findall(r"지적\d\d", section(hidden, "### 머지 전 수정 (25)")))))

    def test_text_cannot_mention_people_or_change_the_structure(self):
        tags = "글 @someone </details> <details><summary>가짜</summary> <img src=x>"
        bad, sections = f"{tags} <!-- x", {"한 줄 요약": tags, "결정할 것": tags, "확인하지 못한 것": f"- {tags} <!-- x"}
        asks = [question(question=bad, risk=bad), question(question=bad, risk=bad)]
        texts = {"title": bad, "scenario": bad, "suggestion": bad, "impact": bad}
        for results in ({"tests": {**result(finding("advisory", **texts), asks=asks), "summary": bad}},
                        {"tests": result(finding(**texts), asks=asks)}, {"tests": result(finding(**texts)), "security": None}):
            text = review.render(results, "abcdef1", "r", describe(sections), [ORDINARY], None)[2]
            with self.subTest(text.splitlines()[1]):
                self.assertIn("### 확인하지 못한 것", text)
                self.assertNotIn("@someone", text)
                self.assertEqual([review.MARKER, "<details>", "<summary>", "</summary>", "</details>"],
                                 re.findall(r"(?<!\\)<(?:!--|/?[a-zA-Z])[^>]*>?", text))

    def test_pull_request_text_cannot_add_headings_rules_or_code_blocks(self):
        bad = ("### 머지 전 수정 (9)", "  # 🟢 자동 머지", "- ### 목록 속 제목", "글\n===", "글\n---", "***", "_ _ _",
               "```java\n닫지 않은 코드", "~~~\n닫지 않은 코드")
        for newline in ("\n", "\r\n"):
            for text in (*bad, "\n".join(bad)):
                for name in ("한 줄 요약", "결정할 것", "확인하지 못한 것"):
                    with self.subTest(text, name=name, newline=newline):
                        fine = body({"tests": result()}, {name: "글"}, newline=newline)
                        moved = body({"tests": result()}, {name: f"{text}\n끝"}, newline=newline)
                        self.assertEqual(structure(fine), structure(moved))
                        self.assertIn("끝", moved.partition(FOLD)[0])

    def test_reviewer_text_cannot_add_headings_rules_or_code_blocks(self):
        def written(**texts):
            asks = [question(**{k: v for k, v in texts.items() if k != "impact"})] * 2
            impact = {k: v for k, v in texts.items() if k == "impact"}
            return [structure(body(results)) for results in (
                {"tests": result(asks=asks)}, {"tests": result(finding(**impact), finding(line=4, repeated=True, **impact))},
                {"tests": result(finding(**impact), asks=asks)})]

        for text in ("### 머지 전 수정 (9)", "글\n\n## 🟢 자동 머지", "- # 목록 속 제목", "1. ### 번호 속 제목", "---", "***", "- - -",
                     "```java", "~~~"):
            for name in ("question", "risk", "impact"):
                with self.subTest(text, name=name):
                    self.assertEqual(written(**{name: "글"}), written(**{name: text}))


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
        self.assertIn(review.NAMES["security"], self.comments[0].partition(FOLD)[0])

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

    def execute(self, results, heads=("abc", "abc"), bodies=None, comment_fails=False, later=None, repository=None,
                previous=None):
        """repository: Git 명령을 실제로 실행할 폴더. 없으면 바뀐 파일이 없는 것처럼 답한다. previous: 이미 있는 검증 댓글."""
        self.events, heads, bodies = [], list(heads), list(bodies or [describe()] * 2)
        self.inspect, real = mock.Mock(return_value=results), review.run

        def run(*args, **kwargs):
            if args[0] == "git" and repository:
                return real(*args, **{**kwargs, "cwd": repository})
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
                self.comment = json.loads(kwargs["input"])["body"]
            elif "/comments" in text and previous:
                return json.dumps({"id": 1, "body": previous, "login": ""})
            return ""

        with mock.patch.multiple(review, run=run, merge_commit=lambda *_: "HEAD", inspect=self.inspect), \
                contextlib.redirect_stdout(io.StringIO()):
            return review.review("7", "https://example.test/o/r")

    def test_comment_is_written_before_the_final_status(self):
        for data, state, description, code in (
                (result(), "success", "통과", 0), (result(asks=[question()]), "success", review.HUMAN, 0),
                (result(finding()), "failure", "수정 필요", 1),
                (result(finding(repeated=True)), "failure", "수정 필요", 1), (None, "error", "검증 미완료", 2)):
            self.assertEqual(code, self.execute({"tests": data}))
            self.assertEqual(["pending", "comment", state], self.events)
            self.assertEqual(f"description={description}", self.description)

    def test_fork_is_refused_before_its_code_is_touched(self):
        fork = json.dumps({**PR, "isCrossRepository": True})
        with mock.patch.multiple(review, run=mock.Mock(return_value=fork), merge_commit=mock.DEFAULT,
                                 inspect=mock.DEFAULT) as mocks, self.assertRaises(review.Stop):
            review.review("7", "https://example.test/o/r")
        mocks["merge_commit"].assert_not_called()
        mocks["inspect"].assert_not_called()

    def test_human_request_is_passed_to_the_merge_step(self):
        self.execute({"security": result(asks=[question()])})
        self.assertIn(merge.AI_HUMAN, self.description)
        self.execute({"security": result()}, bodies=[describe({"결정할 것": "보관 기간"})] * 2)
        self.assertIn(merge.AI_HUMAN, self.description)
        self.execute({"security": result()})
        self.assertNotIn(merge.AI_HUMAN, self.description)

    def test_problems_in_the_existing_comment_survive_an_incomplete_review(self):
        self.assertEqual(2, self.execute({"tests": None}, previous=body({"tests": result(finding(title="남은 지적"))})))
        self.assertIn("남은 지적", self.comment)

    def test_changed_files_include_the_old_name_of_a_moved_file(self):
        moved, korean = PROTECTED, "src/test/java/com/covia/api/화상Test.java"
        config = {"GIT_CONFIG_GLOBAL": os.devnull, "GIT_CONFIG_NOSYSTEM": "1"}
        with tempfile.TemporaryDirectory() as folder, mock.patch.dict(os.environ, config):
            def git(*args):
                review.run("git", "-c", "user.name=t", "-c", "user.email=t@example.test", "-c", "gc.auto=0",
                           "-c", "maintenance.auto=false", *args, cwd=folder)

            def change(name, act):
                """main에서 갈라진 브랜치의 변경을 GitHub처럼 main과 합친다."""
                git("checkout", "-qb", name)
                act()
                git("add", "-A")
                git("commit", "-qm", name)
                git("checkout", "-q", "main")
                git("commit", "-qm", "main", "--allow-empty")
                git("merge", "-q", "--no-ff", "-m", "merge", name)

            root = Path(folder)
            git("init", "-q")
            git("checkout", "-qb", "main")
            for path in (moved, ORDINARY):
                (root / path).parent.mkdir(parents=True)
            (root / moved).write_text("class A {\n    int first;\n    int second;\n}\n")
            git("add", "-A")
            git("commit", "-qm", "base")
            change("move", lambda: (root / moved).rename(root / ORDINARY))
            self.execute({"tests": result()}, repository=folder)
            self.assertIn(merge.AI_HUMAN, self.description)
            self.assertIn(moved, self.comment)

            (root / korean).parent.mkdir(parents=True)
            change("korean", lambda: (root / korean).write_text("class B {}\n"))
            self.execute({"tests": result()}, repository=folder)
            self.assertNotIn(merge.AI_HUMAN, self.description, "한글 파일 이름을 잘못 읽음")

    def assert_refused(self, body, *missing):
        """Codex를 실행하지 않고, 빠진 항목만 모두 알린다."""
        with self.assertRaises(review.Stop) as stopped:
            self.execute({"tests": result()}, bodies=[body, body])
        self.inspect.assert_not_called()
        self.assertNotIn(self.events[-1:], (["pending"], ["success"]))
        self.assertEqual(set(missing), {name for name in SECTIONS if name in str(stopped.exception)})

    def test_incomplete_description_is_refused_before_the_review(self):
        template = TEMPLATE.read_text(encoding="utf-8")
        for body in ("", template, template.replace("\n", "\r\n")):
            self.assert_refused(body, *SECTIONS)
        for newline in ("\n", "\r\n"):
            self.assert_refused(describe({"결정할 것": None, "확인한 것": "<!-- 테스트\n## 결과 -->"}, newline),
                                "결정할 것", "확인한 것")
        self.assert_refused(describe({"확인하지 못한 것": "\n<details>\n\n접은 글\n\n</details>"}), "확인하지 못한 것")
        self.assert_refused(describe().replace("## 달라지는 점", "### 달라지는 점"), "달라지는 점")
        for body in HIDDEN:
            with self.subTest(body):
                self.assert_refused(body, *SECTIONS)
                self.assert_refused(body.replace("\n", "\r\n"), *SECTIONS)

    def test_complete_description_is_reviewed(self):
        filled = re.sub("^## .+$", r"\g<0>\n\n없음", TEMPLATE.read_text(encoding="utf-8"), flags=re.M)
        reordered = "\n\n".join(f"## {name}\n{text}" for name, text in [("배경", ""), *reversed(SECTIONS.items())])
        # 닫힌 뒤의 제목은 다시 항목이다.
        after = [f"{closed}\n\n{describe()}" for closed in (
            "<details>\n\n접은 글\n\n</details>", "<details><summary>한 줄</summary>접은 글</details>", "```\n## 코드\n```", "~~~\n```\n~~~")]
        for body in (filled, filled.replace("\n", "\r\n"), reordered, *after):
            with self.subTest(body):
                self.assertEqual(0, self.execute({"tests": result()}, bodies=[body, body]))

    def test_heading_in_a_code_block_does_not_end_the_section(self):
        shown = comment({"tests": result()}, {"확인하지 못한 것": "```\n## 결정할 것\n예시\n```\n실제 기기"})[2]
        self.assertIn("실제 기기", section(shown, "### 확인하지 못한 것"))
        self.assertNotIn("### 결정할 것", shown)

    def test_interrupted_review_never_records_success(self):
        for options in ({"later": {"isDraft": True}}, {"later": {"baseRefName": "dev"}}, {"heads": ("abc", "new")},
                        {"bodies": (describe(), describe() + "수정")}, {"comment_fails": True}):
            with self.assertRaises(review.Stop):
                self.execute({"tests": result()}, **options)
            self.assertEqual(["pending", "error"], self.events)


if __name__ == "__main__":
    unittest.main()

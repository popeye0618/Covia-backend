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
SECTIONS = {"요약": "게스트가 화상에 들어간다.", "변경 사항": "입장 버튼이 생긴다.", "개발 AI가 정한 것": "없음",
            "되돌리는 방법": "이 PR을 되돌린다.", "확인한 것": "전체 테스트 통과", "확인하지 못한 것": "없음"}
TEMPLATE = Path(__file__).parent.parent / "pull_request_template.md"
KINDS = {"access": "권한", "data": "데이터", "settings": "설정·비용", "gate": "검증 규칙"}
# 스크립트가 쓰는 문구는 사실만 적고 무엇을 하라고 안내하지 않는다.
GUIDANCE = "하실 일|세요|[?？🟢🔴🟡🟠⚪]|<details|고칠 것|결정할 것"
# GitHub이 본문에 남기는 각주 번호. 내용은 본문 맨 뒤에 있다.
FOOTNOTE = '<sup><a href="#user-content-fn-1" id="user-content-fnref-1" data-footnote-ref="" aria-describedby="footnote-label">1</a></sup>'
ME = "reviewer-1"  # 검증을 실행하는 GitHub 사용자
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
    body = source(describe())

    def run(*args, **kwargs):
        if args[:3] == ("gh", "repo", "view"):
            return "https://example.test/o/r"
        if args[:3] == ("gh", "pr", "view"):
            return json.dumps({**PR, "title": "t", "body": body, "headRefOid": "abc",
                               "url": "https://example.test/o/r/pull/7"})
        if "markdown" in args:
            return rendered(args, kwargs.get("input"), body)
        if sends_input(args):
            record("comment", json.loads(kwargs["input"])["body"])
        for arg in args:
            if arg.startswith("state="):
                record("state", arg.removeprefix("state="))
        return ""

    with mock.patch.multiple(review, run=run, merge_commit=lambda *_: "m", snapshot=mock.DEFAULT):
        return review.main("7")


def source(html):
    """가짜 마크다운 원문. 변환하기 전에는 태그가 없어서, 변환 결과 대신 원문을 읽은 구현은 항목을 찾지 못한다."""
    return html and html.replace("<", "‹")


def sends_input(args):
    """--input 바로 뒤에 -가 없으면 gh는 넘겨받은 내용을 보내지 않는다."""
    return ("--input", "-") in zip(args, args[1:])


def rendered(args, request, body):
    """GitHub의 마크다운 변환 API. PR 본문의 원문을 gfm으로 보내야 변환한 HTML을 준다."""
    if args[:3] != ("gh", "api", "markdown") or not sends_input(args) or json.loads(request) != {"text": body or "", "mode": "gfm"}:
        raise AssertionError(f"본문 변환 요청이 틀림: {args} {request}")
    return (body or "").replace("‹", "<")


def describe(changes=None):
    """GitHub이 변환한 PR 본문. 값이 None인 항목은 제목째 뺀다."""
    sections = {**{name: f"<p>{text}</p>" for name, text in SECTIONS.items()}, **(changes or {})}
    return "\n".join(f"<h2>{name}</h2>\n{text}" for name, text in sections.items() if text is not None)


def finding(severity="blocker", **changes):
    return {"severity": severity, "file": "a/B.java", "line": 3, "title": "제목", "scenario": "상황",
            "suggestion": "방향", "impact": "결과", "repeated": False, "category": "notice", **changes}


def change(kind="access", **changes):
    return {"kind": kind, "change": "바뀜", "risk": "위험", "file": "a/C.java", "line": 5, **changes}


def result(*findings, changes=(), detail="코드를 읽음", summary="확인함"):
    return {"summary": summary, "detail": detail, "changes": list(changes), "findings": list(findings)}


def reviews(**given):
    """적지 않은 검증자는 문제를 찾지 못한 것으로 채운다."""
    return {name: given.get(name, result()) for name in review.NAMES}


def comment(results, files=(ORDINARY,), previous=None):
    """댓글 본문. GitHub에서 표나 제목이 앞 문단에 붙어 깨지지 않는지도 확인한다."""
    text = review.render(results, "abcdef1234", "https://example.test/r", list(files), previous)[2]
    lines = text.splitlines()
    for before, line in zip(lines, lines[1:]):
        joined = line.startswith("**[") and before or line.startswith("|") and before and before[0] not in "|#"
        if joined or before.startswith("|") and line and line[0] != "|":
            raise AssertionError(f"앞줄에 붙음: {before!r} {line!r}")
    folded = re.findall(r"(?<!\\)</?details\b", text)
    if folded and (folded != ["<details", "</details"] or not text.rstrip().endswith("</details>")):
        raise AssertionError(f"Minor 지적만 맨 아래에 접고 닫아야 함: {folded} {text[-200:]!r}")
    return text


def structure(text):
    """제목, 구분선, 코드 블록을 만드는 줄과 지적의 제목 줄, 표의 줄 수. 목록이나 인용 안에서도 만들어진다."""
    made = [line for line in text.splitlines() if re.match(
        r"(?:\s|>|[-*+]\s|\d+[.)]\s)*(?:#{1,6}(?:\s|$)|```|~~~|(?:=+|-+|([-*_])(?:\s*\1){2,})\s*$)|\s*\*\*\[", line)]
    return made, len(re.findall(r"^\|", text, re.M))


def section(text, heading):
    """heading으로 시작하는 제목부터 같은 수준의 다음 제목 앞까지. 없으면 빈 문자열이다."""
    level = heading.index(" ")
    found = re.search(rf"^{re.escape(heading)}.*?(?=^#{{1,{level}}} |\Z)", text, re.M | re.S)
    return found[0].strip() if found else ""


def table(text, heading):
    """heading 아래 표의 칸. 첫 줄은 열 이름이고 구분 줄은 뺀다."""
    rows = [[cell.strip() for cell in re.split(r"(?<!\\)\|", line)[1:-1]]
            for line in section(text, heading).splitlines() if line.startswith("|")]
    if rows and not all(re.fullmatch(":?-+:?", cell) for cell in rows[1]):
        raise AssertionError(rows)
    return rows[:1] + rows[2:]


def blocks(part):
    """지적과 주요 변경을 제목 줄부터 하나씩 나눈다."""
    return ["**[" + block.strip() for block in part.replace("\n</details>", "").split("\n**[")[1:]]


def field(text, name, result=""):
    """한 분야의 상세 설명에 있는 지적과 주요 변경."""
    return blocks(section(text, f"#### {review.NAMES[name]} · {result}"))


def minors(text):
    return blocks(section(text, "### Minor 지적"))


def important(text, name):
    return [block for block in field(text, name) if block.startswith(("**[Blocker", "**[Major"))]


def shorten(block):
    """길이 제한으로 줄인 지적. 제목 줄, 구분, 위치만 남는다."""
    return "\n".join(line for line in block.splitlines() if not re.match(r"\s*- \W*(?:영향|문제|제안)", line))


def titles(found):
    return [block.splitlines()[0] for block in found]


def labels(block):
    return re.findall(r"^\s*- \W*(\w+)", block, re.M)


class ParseTest(unittest.TestCase):
    def broken(self, item, **wrong):
        """item에서 한 가지만 틀린 것들."""
        yield from ({k: v for k, v in item.items() if k != missing} for missing in item)
        yield {**item, "extra": ""}
        yield from ({**item, key: value} for key, values in wrong.items() for value in values)

    def test_malformed_output_is_rejected(self):
        good = result(finding(), changes=[change()])
        self.assertEqual(good, review.parse(json.dumps(good)))
        self.assertEqual(result(), review.parse(json.dumps(result())))
        texts, lines = {"file": [None], "line": ["3", True, None]}, ["", None, {}]
        bad = [*self.broken(good, summary=[None], detail=[None, []], changes=[*lines, ["변경"]], findings=[*lines, ["지적"]])]
        bad += [{**good, "findings": [finding(), item]} for item in self.broken(
            finding(), severity=["blocking", "advisory", "Blocker", None], title=[None], scenario=[None], suggestion=[None], impact=[None],
            repeated=["false", 0, None], category=["other", "결정할 것", None], **texts)]
        bad += [{**good, "changes": [change(), item]} for item in self.broken(
            change(), kind=["other", None], change=[None], risk=[None], **texts)]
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

        check(review.SCHEMA, result(finding(), changes=[change()]))
        self.assertEqual(set(KINDS), set(review.SCHEMA["properties"]["changes"]["items"]["properties"]["kind"]["enum"]))
        fields = review.SCHEMA["properties"]["findings"]["items"]["properties"]
        self.assertEqual({"blocker", "major", "minor"}, set(fields["severity"]["enum"]))
        self.assertEqual({"decision", "notice", "test"}, set(fields["category"]["enum"]))


class VerdictTest(unittest.TestCase):
    def test_state_and_manual_merge_are_decided_separately(self):
        changed, again, major = result(changes=[change()]), finding(repeated=True), finding("major")
        for results, files, state, title, manual in (
                (reviews(security=result(finding()), tests=None), [ORDINARY], "error", "미완료", False),
                (reviews(security=changed, tests=None), [ORDINARY], "error", "미완료", True),
                (reviews(security=result(major), tests=None), [ORDINARY], "error", "미완료", True),
                ({}, [], "error", "미완료", False),
                ({"security": result()}, [], "error", "미완료", False),
                (reviews(tests=result(finding("minor"), again)), [ORDINARY], "failure", "수정 필요", False),
                (reviews(tests=result(finding())), [ORDINARY, PROTECTED], "failure", "수정 필요", True),
                (reviews(tests=result(major, finding()), security=result(major)), [ORDINARY], "failure", "수정 필요", True),
                (reviews(tests=result(major)), [ORDINARY], "success", "통과", True),
                (reviews(tests=result(finding("major", category="test"))), [ORDINARY], "success", "통과", True),
                (reviews(tests=result(finding("major", category="decision"))), [ORDINARY], "success", "통과", True),
                (reviews(tests=result(finding("major", repeated=True), finding("minor"))), [ORDINARY], "success", "통과", True),
                (reviews(tests=changed), [ORDINARY], "success", "통과", True),
                (reviews(), [ORDINARY, PROTECTED], "success", "통과", True),
                (reviews(tests=result(finding("minor", repeated=True, category="decision"))), [ORDINARY], "success", "통과", False)):
            with self.subTest(title, files=files, manual=manual):
                actual, needs_human, text = review.render(results, "abcdef1234", "https://example.test/r", files, None)
                self.assertEqual((state, manual), (actual, needs_human))
                lines = [line for line in text.splitlines() if line]
                self.assertEqual([review.MARKER, f"## 검증 결과: {title}"], lines[:2])
                self.assertEqual(f"기준 커밋 abcdef1 · Codex · {'수동' if manual else '자동'} 머지 대상", lines[2].replace("`", ""))

    def test_every_kind_of_change_needs_a_manual_merge(self):
        for kind in KINDS:
            for name in review.NAMES:
                with self.subTest(kind, name=name):
                    results = reviews(**{name: result(changes=[change(kind)])})
                    self.assertIs(True, review.render(results, "abcdef1", "r", [ORDINARY], None)[1])

    def test_path_rule_is_shared_with_the_merge_step(self):
        with mock.patch.object(merge, "AUTO", re.compile("^odd/")):
            for name, manual in (("odd/a", False), (ORDINARY, True)):
                self.assertIs(manual, review.render(reviews(), "abcdef1", "r", [name], None)[1])


class CommentTest(unittest.TestCase):
    def assert_order(self, text, *parts):
        places = [text.find(part) for part in parts]
        self.assertNotIn(-1, places, (parts, text))
        self.assertEqual(sorted(places), places, text)

    def test_empty_parts_are_omitted(self):
        self.assertEqual(["### 분야별 요약", "### 상세 설명"], re.findall("^### .*", comment(reviews()), re.M))
        text = comment(reviews(tests=result(changes=[change()])), files=[PROTECTED])
        self.assertEqual(["### 분야별 요약", "### 주요 변경", "### 수동 머지 대상 파일", "### 상세 설명"],
                         re.findall("^### .*", text, re.M))
        text = comment(reviews(tests=result(finding("minor"))))
        self.assertEqual(["### 분야별 요약", "### 상세 설명", "### Minor 지적"], re.findall("^### .*", text, re.M))
        for severity in ("blocker", "major"):
            text = comment(reviews(tests=result(finding(severity), finding("minor"), changes=[change()])), files=[PROTECTED])
            self.assertEqual(["### 분야별 요약", "### 지적 사항", "### 주요 변경", "### 수동 머지 대상 파일", "### 상세 설명",
                              "### Minor 지적"], re.findall("^### .*", text, re.M))

    def test_script_only_states_facts(self):
        previous = comment(reviews(security=result(finding())))
        for results in ({}, reviews(), reviews(tests=result(finding(repeated=True), finding("major", category="decision"), finding("minor"))),
                        reviews(security=None, design=result(changes=[change()]), tests=result(changes=[change()])),
                        reviews(tests=result(*[finding("minor", scenario="상황 " * 300)] * 100, detail="글 " * 40000)),
                        reviews(tests=result(*[finding("major", scenario="상황 " * 300)] * 100)),
                        reviews(tests=result(*[finding(scenario="상황 " * 300)] * 100))):
            text = comment(results, [PROTECTED] + [f"a/{n}" for n in range(60)], previous)
            # 구분 이름과 접힌 Minor 지적은 정해진 자리에만 쓴다.
            text = re.sub(r"^\| (?:고칠|결정할) 것 (?=\|)|^\s*- \W*구분\W+결정할 것$|^### Minor 지적\n+<details>", "", text, flags=re.M)
            self.assertNotRegex(text, GUIDANCE)

    def test_every_reviewer_has_a_row_in_order(self):
        rows = table(comment(reviews(
            correctness=result(finding("minor", repeated=True), finding(), finding("major"), finding(repeated=True), summary="겹침 있음"),
            security=None, tests=result(finding("minor"), finding("major", repeated=True), finding("major", repeated=True),
                                        finding("major"), summary="빠짐 있음"))), "### 분야별 요약")
        self.assertEqual([["분야", "결과", "Blocker", "Major", "Minor", "요약"],
                          ["코드 품질", "통과", "0", "0", "0", "확인함"],
                          ["정확성·동시성", "수정 필요", "2 (반복 1)", "1", "1", "겹침 있음"],
                          ["보안·인가", "미완료", "-", "-", "-", "검증이 끝나지 않음"],
                          ["테스트", "통과", "0", "3 (반복 2)", "1", "빠짐 있음"],
                          ["설계·API", "통과", "0", "0", "0", "확인함"], ["DB", "통과", "0", "0", "0", "확인함"]], rows)
        self.assertEqual(["미완료"] * len(review.NAMES), [row[1] for row in table(comment({}), "### 분야별 요약")[1:]])

    def test_blockers_and_majors_are_listed_by_group(self):
        text = comment(reviews(
            database=result(finding("major", title="DB 정할 일", category="decision", line=1), finding("minor", title="DB 작음"),
                            finding(title="DB 막음", repeated=True, file="a/D.sql", line=9)),
            quality=result(finding("minor", title="품질 작음", category="decision"), finding("major", title="품질 시험", category="test", line=2),
                           finding("major", title="품질 한계", line=4)),
            tests=result(finding("major", title="테스트 한계", repeated=True, line=5), finding(title="테스트 막음", category="decision"),
                         finding("major", title="테스트 정할 일", category="decision", line=6), finding(title="테스트 또 막음", category="test"))))
        rows = table(text, "### 지적 사항")
        self.assertEqual([["구분", "등급", "분야", "내용"],
                          ["고칠 것", "Blocker", "테스트", "테스트 막음"], ["고칠 것", "Blocker", "테스트", "테스트 또 막음"],
                          ["고칠 것", "Blocker · 반복", "DB", "DB 막음"],
                          ["결정할 것", "Major", "테스트", "테스트 정할 일"], ["결정할 것", "Major", "DB", "DB 정할 일"],
                          ["알아둘 것", "Major", "코드 품질", "품질 한계"], ["알아둘 것", "Major · 반복", "테스트", "테스트 한계"],
                          ["테스트 제안", "Major", "코드 품질", "품질 시험"]], [row[:4] for row in rows])
        self.assertEqual("위치", rows[0][4])
        self.assertRegex(rows[3][4], r"^\[`?D\.sql:9`?\]\(https://example\.test/r/blob/abcdef1234/a/D\.sql#L9\)$")

    def test_majors_of_several_reviewers_on_one_line_need_a_decision(self):
        def major(category="notice", **changes):
            return finding("major", category=category, **changes)

        decide, notice, test = "결정할 것", "알아둘 것", "테스트 제안"
        for name, quality, tests, expected in (
                ("같은 줄", [major()], [major("test")], ([decide], [decide])),
                ("같은 줄에 둘과 하나", [major(), major("test")], [major()], ([decide] * 2, [decide])),
                ("같은 줄이 아닌 것은 그대로", [major(), major("test", line=9)], [major()], ([decide, test], [decide])),
                ("한 검증자", [major(), major("test")], [], ([notice, test], [])),
                ("다른 줄", [major()], [major("test", line=4)], ([notice], [test])),
                ("다른 파일", [major()], [major("test", file="b/B.java")], ([notice], [test])),
                ("다른 등급", [major()], [finding(), finding("minor")], ([notice], []))):
            with self.subTest(name):
                text = comment(reviews(quality=result(*quality), tests=result(*tests)))
                rows = [row for row in table(text, "### 지적 사항")[1:] if row[1] == "Major"]
                for reviewer, groups in zip(("quality", "tests"), expected):
                    self.assertEqual(sorted(groups), sorted(row[0] for row in rows if row[2] == review.NAMES[reviewer]))
                    written = [block for block in field(text, reviewer) if block.startswith("**[Major]")]
                    self.assertEqual(sorted(groups), sorted(re.search(r"^\s*- \W*구분\W+(.+)", block, re.M)[1] for block in written))

    def test_minors_are_folded_at_the_bottom(self):
        text = comment(reviews(
            database=result(finding("minor", title="DB 작음"), finding(title="DB 막음")),
            quality=result(finding("minor", title="품질 작음", repeated=True, file="a/D.java", line=7, impact="읽기 어려움",
                                   scenario="두 번 적음", suggestion="하나로 합침"), finding("minor", title="품질 또 작음"))))
        self.assertRegex(section(text, "### Minor 지적"), r"^### Minor 지적\n+<details>\s*<summary>3건</summary>\n\n")
        found = minors(text)
        self.assertEqual(["**[Minor] 품질 작음**", "**[Minor] 품질 또 작음**", "**[Minor] DB 작음**"], titles(found))
        for block, name in zip(found, ("코드 품질", "코드 품질", "DB")):
            self.assertEqual(["분야", "위치", "영향", "문제", "제안"], labels(block))
            self.assertRegex(block, rf"- \W*분야\W+{name}\n")
        self.assert_order(found[0], "(https://example.test/r/blob/abcdef1234/a/D.java#L7)", "읽기 어려움", "두 번 적음", "하나로 합침")
        self.assertEqual(3, text.count("작음"), "Minor를 다른 곳에도 씀")

    def test_text_cannot_break_a_table(self):
        for bad in ("앞 | 뒤", "앞\n뒤", "앞\r\n\r\n| 뒤 |", "앞 `a|b` \\| 뒤", "|", "뒤\\"):
            with self.subTest(bad):
                text = comment(reviews(tests=result(finding(title=bad, file="a|b.java"), summary=bad,
                                                    changes=[change(change=bad, risk=bad, file="a|b.java")])))
                for heading, count, last in (("### 분야별 요약", len(review.NAMES), "DB"), ("### 지적 사항", 1, "고칠 것"),
                                             ("### 주요 변경", 1, "권한")):
                    rows = table(text, heading)
                    self.assertEqual([len(rows[0])] * (count + 1), [len(row) for row in rows], text)
                    self.assertEqual(last, rows[-1][0])

    def test_changes_of_one_kind_come_from_the_reviewer_in_charge(self):
        for kind, owner in (("access", "security"), ("data", "database"), ("settings", "design"), ("gate", "design")):
            results = reviews(**{name: result(changes=[change(kind, change=f"{name}-1"), change(kind, change=f"{name}-2")])
                                 for name in review.NAMES})
            for chosen in (owner, "quality"):
                with self.subTest(kind, chosen=chosen):
                    text = comment(results)
                    rows = table(text, "### 주요 변경")
                    self.assertEqual(["분류", "바뀐 내용", "잘못되면 생기는 일", "위치"], rows[0])
                    self.assertEqual([[KINDS[kind], f"{chosen}-{n}", "위험"] for n in (1, 2)], [row[:3] for row in rows[1:]])
                    self.assertIn("(https://example.test/r/blob/abcdef1234/a/C.java#L5)", rows[1][3])
                    self.assertRegex(rows[1][3], r"^\[`?C\.java:5`?\]\(")
                    for name, data in results.items():
                        left = [f"**[주요 변경] {item['change']}**" for item in data["changes"] if name != chosen]
                        written = field(text, name)
                        self.assertEqual(left, titles(written))
                        for block in written:
                            for part in (KINDS[kind], "위험", "/a/C.java#L5)"):
                                self.assertIn(part, block)
                    results[owner] = result()

    def test_every_kind_of_change_is_in_the_table(self):
        text = comment(reviews(security=result(changes=[change("access"), change("gate", change="규칙 완화")]),
                               database=result(changes=[change("data"), change("access", change="다른 권한")])))
        self.assertEqual({("권한", "바뀜"), ("검증 규칙", "규칙 완화"), ("데이터", "바뀜")},
                         {tuple(row[:2]) for row in table(text, "### 주요 변경")[1:]})
        self.assertEqual(["**[주요 변경] 다른 권한**"], titles(field(text, "database")))
        self.assertEqual([], field(text, "security"))

    def test_manual_files_are_listed_and_counted(self):
        listed = section(comment(reviews(), [ORDINARY, PROTECTED]), "### 수동 머지 대상 파일")
        self.assertIn(PROTECTED, listed)
        self.assertNotIn(ORDINARY, listed)
        files = [f"config/{n:02}.xml" for n in range(65)]
        listed = section(comment(reviews(), files), "### 수동 머지 대상 파일")
        self.assertEqual(50, sum(name in listed for name in files))
        self.assertRegex(listed, r"(?<!\d)15개")

    def test_details_start_with_what_failed(self):
        text = comment(reviews(quality=result(finding("major")), correctness=None, tests=result(finding()), database=result(finding()), security=None))
        self.assertEqual(["테스트 · 수정 필요", "DB · 수정 필요", "정확성·동시성 · 미완료", "보안·인가 · 미완료",
                          "코드 품질 · 통과", "설계·API · 통과"],
                         re.findall("^#### (.*)", section(text, "### 상세 설명"), re.M))

    def test_detail_keeps_its_lines_and_every_finding_is_explained(self):
        text = comment(reviews(tests=result(
            finding("minor", title="의견"), finding("major", title="셋째", repeated=True),
            finding(title="첫째", file="a/D.java", line=7, impact="자리가 남음", scenario="두 번 나감", suggestion="한 번만 처리"),
            finding("major", title="넷째", category="test"), finding(title="둘째", repeated=True),
            detail="호출부를 읽음.\n\n- 하나\n- 둘\n\n남은 것은 없음.")))
        written = section(text, "#### 테스트 · 수정 필요")
        self.assertLess({"호출부를 읽음.", "- 하나", "- 둘", "남은 것은 없음."}, set(written.splitlines()))
        self.assert_order(written, "호출부를 읽음.", "- 하나\n- 둘", "남은 것은 없음.", "**[")
        found = field(text, "tests")
        self.assertEqual(["**[Blocker] 첫째**", "**[Blocker · 반복] 둘째**", "**[Major · 반복] 셋째**", "**[Major] 넷째**"], titles(found))
        common = ["위치", "영향", "문제", "제안"]
        self.assertEqual([common] * 2 + [["구분", *common]] * 2, [labels(block) for block in found])
        self.assertRegex(found[2], r"- \W*구분\W+알아둘 것\n")
        self.assertRegex(found[3], r"- \W*구분\W+테스트 제안\n")
        items = [line for line in found[0].splitlines()[1:] if line]
        for item, label, value in zip(items, ("위치", "영향", "문제", "제안"), (
                "(https://example.test/r/blob/abcdef1234/a/D.java#L7)", "자리가 남음", "두 번 나감", "한 번만 처리")):
            self.assertRegex(item, rf"^\s*- .*{label}.*{re.escape(value)}")
        self.assertEqual(4, len(items))

    def test_unfinished_field_keeps_its_unresolved_findings(self):
        first = comment(reviews(
            tests=result(finding("minor", title="의견"), finding("major", title="셋째"), finding(title="첫째 @someone <b>", repeated=True),
                         finding(title="둘째", line=9), changes=[change(change="표에 없는 변경")], detail="지난 설명"),
            design=result(finding("minor", title="작은 의견")), database=result(finding("major", title="맨 뒤 분야", repeated=True, category="test")),
            security=result(finding(title="다른 분야"), changes=[change()])))
        second = comment(reviews(tests=None, design=None, database=None), previous=first)
        self.assertEqual(["**[Blocker · 반복]", "**[Blocker]", "**[Major]"], [b.partition("]")[0] + "]" for b in field(first, "tests")[:3]])
        self.assertEqual(field(first, "tests")[:3], field(second, "tests", "미완료"))
        self.assertEqual(1, len(field(first, "database", "통과")))
        self.assertEqual(field(first, "database", "통과"), field(second, "database", "미완료"))
        self.assertIn("이번 검증이 끝나지 않았습니다.", section(second, "#### 테스트 · 미완료"))
        for gone in ("의견", "표에 없는 변경", "지난 설명", "다른 분야", "### 지적 사항", "Minor 지적", "details"):
            self.assertNotIn(gone, second)
        third = comment(reviews(tests=None, design=None, database=None, security=None), previous=second)
        for name in ("테스트", "설계·API", "DB"):
            self.assertEqual(section(second, f"#### {name} · 미완료"), section(third, f"#### {name} · 미완료"))
        for text in (second, third):
            self.assertEqual(2, text.count("직전 검증에서 남은 지적:"))
            self.assertIn("수동 머지 대상", text, "남은 지적이 있는데 자동 머지 대상으로 보임")
            self.assertEqual(["검증이 끝나지 않음 · 직전 지적 3건 남음", "검증이 끝나지 않음", "검증이 끝나지 않음 · 직전 지적 1건 남음"],
                             [row[-1] for row in table(text, "### 분야별 요약")[4:]])
        self.assertEqual("검증이 끝나지 않음", table(third, "### 분야별 요약")[3][-1])
        self.assertEqual([], field(third, "security"))
        self.assertNotIn("직전 검증", comment(reviews(), previous=third))

    def test_previous_comment_in_another_format_is_harmless(self):
        former = (f"{review.MARKER}\n## 🔴 수정 중\n\n<details><summary>기술 상세</summary>\n\n### 머지 전 수정 (1)\n\n- **옛 지적** · 테스트\n\n"
                  "기준 커밋 `1234567` · Codex\n\n</details>")
        text = comment(reviews(tests=None), previous=former)
        self.assertEqual(comment(reviews(tests=None)), text)

    def test_reviewer_text_cannot_mention_people_or_add_html(self):
        bad = "글 @someone </details> <details><summary>가짜</summary> <img src=x> <!-- x"
        texts = {"title": bad, "scenario": bad, "suggestion": bad, "impact": bad}
        given = result(finding(**texts), finding("major", **texts), finding("minor", **texts), summary=bad, detail=f"{bad}\n- {bad}",
                       changes=[change(change=bad, risk=bad)])
        text = comment(reviews(tests=given, security=given))
        self.assertNotIn("@someone", text)
        self.assertEqual([review.MARKER, "<details>", "<summary>", "</summary>", "</details>"], re.findall(r"(?<!\\)<(?:!--|/?[a-zA-Z])[^>]*>?", text))

    def test_reviewer_text_cannot_add_headings_rules_code_blocks_or_findings(self):
        def written(**texts):
            def chosen(item):
                return {**item, **{key: value for key, value in texts.items() if key in item}}

            found = [chosen(finding(severity)) for severity in ("blocker", "major", "minor")]
            given = chosen(result(*found, changes=[chosen(change())]))
            return comment(reviews(tests=given, security=given))

        fake = "글\n\n#### DB · 수정 필요\n\n**[Blocker] 가짜**\n- 영향: 없음\n\n**[Major] 가짜**\n- 영향: 없음"
        for name in ("summary", "detail", "title", "impact", "scenario", "suggestion", "change", "risk"):
            fine = structure(written(**{name: "글"}))
            for text in (fake, "### 상세 설명", "  # 제목", "- ### 목록 속 제목", "글\n===", "글\n---", "***", "- ---", "```java\n글",
                         "~~~\n글", "**[Blocker] 가짜**", "글\n  **[Major] 가짜**", "글\r\n\r\n**[Blocker · 반복] 가짜**",
                         "| Blocker | DB |\n| --- | --- |\n| 가짜 | 가짜 |"):
                with self.subTest(text, name=name):
                    self.assertEqual(self.masked(fine), self.masked(structure(written(**{name: text}))))
        later = comment(reviews(database=None), previous=comment(reviews(database=result(detail=fake), tests=result(detail=fake))))
        self.assertNotIn("가짜", later)

    def masked(self, made):
        """지적과 주요 변경의 제목 줄은 글이 달라도 종류와 개수가 같으면 된다."""
        lines, rows = made
        return [re.sub(r"^(\*\*\[[^]]+\]).*", r"\1", line) for line in lines], rows

    def test_long_comment_loses_the_least_important_first(self):
        previous = comment(reviews(security=result(finding(title="직전 지적"), finding("major", title="직전 보통"))))
        shortened, long = "생략|줄였|줄임|제외", "긴 설명 " * 200
        # 먼저 줄이는 것부터 적는다. 글이 온전히 남았는지는 끝에 붙인 표시로 센다.
        order = ("작음끝", "설명끝", "변경끝", "보통끝", "막음끝")

        def given(huge):
            """huge에 해당하는 글만 제한을 넘게 늘린다. 표에 싣는 내용은 늘리지 않는다."""
            def size(mark):
                return (100, long) if mark == huge else (2, "")

            found = []
            for severity, mark in (("minor", order[0]), ("major", order[3]), ("blocker", order[4])):
                count, text = size(mark)
                found += [finding(severity, title=f"{severity}{n:02}", line=n, suggestion=text + mark) for n in range(count)]
            count, text = size(order[2])
            detail = size(order[1])[1] * 40 + order[1]
            return reviews(tests=result(*found, detail=detail, changes=[change(risk=text + order[2])] * count),
                           security=None, design=result(changes=[change("settings")]), database=result(detail=detail),
                           quality=result(changes=[change(change="먼저 적음")]))

        for place, huge in enumerate((*order, None)):
            with self.subTest(huge):
                results = given(huge)
                text = comment(results, [PROTECTED], previous)
                with mock.patch.object(review, "MAX_COMMENT", 10 ** 9):
                    whole = comment(results, [PROTECTED], previous)
                self.assertNotRegex(whole, shortened)
                if huge is None:
                    self.assertEqual(whole, text)
                    continue
                top, _, details = text.partition("### 상세 설명")
                self.assertEqual(whole.partition("### 상세 설명")[0], top)
                expected = {name: 100 if mark == huge else 2 for name, mark in (("Blocker", order[4]), ("Major", order[3]), ("Minor", order[0]))}
                self.assertEqual([str(n) for n in expected.values()], table(text, "### 분야별 요약")[4][2:5])
                rows = [row[1] for row in table(text, "### 지적 사항")[1:]]
                self.assertEqual({**expected, "Minor": 0}, {name: rows.count(name) for name in expected})
                self.assertRegex(next(line for line in details.splitlines() if line), shortened)

                counts = {mark: details.count(mark) for mark in order}
                self.assertEqual([0] * place, [counts[mark] for mark in order[:place]], "덜 중요한 것이 남음")
                self.assertLess(counts[huge], 2 if huge == order[1] else 100)
                self.assertEqual([2] * (4 - place), [counts[mark] for mark in order[place + 1:]], "더 중요한 것을 줄임")
                self.assertLessEqual(len(text), 65536)  # GitHub의 제한
                self.assertGreater(len(text), review.MAX_COMMENT - (len(long) * 41 if huge == order[1] else len(long) + 300), "필요 이상으로 줄임")

                # 지적은 빠지지 않고, 뒤에 있는 것부터 짧아진다.
                cut = {"**[Blocker": [], "**[Major": []}
                for name in ("tests", "security"):  # 수정 필요가 미완료보다 앞이다.
                    full, left = important(whole, name), important(text, name)
                    self.assertEqual(titles(full), titles(left))
                    for before, after in zip(full, left):
                        self.assertIn(after, (before, shorten(before)))
                        cut[before.partition("]")[0]].append(after != before)
                self.assertEqual({key: sorted(value) for key, value in cut.items()}, cut)
                self.assertEqual([huge in order[3:], huge == order[4]], [any(cut["**[Major"]), any(cut["**[Blocker"])])
                self.assertEqual(1, text.count("직전 검증에서 남은 지적:"))

                # 줄인 댓글에서도 다음 검증이 지적을 모두 이어받는다. 이미 짧은 지적은 다시 줄여도 그대로다.
                later = comment(reviews(tests=None, security=None), previous=text)
                for name in ("tests", "security"):
                    self.assertEqual(important(text, name), field(later, name, "미완료"))
                self.assertIn(" · 수동 머지 대상", later)
                self.assertEqual([f"검증이 끝나지 않음 · 직전 지적 {n}건 남음" for n in (2, expected["Blocker"] + expected["Major"])],
                                 [row[-1] for row in table(later, "### 분야별 요약")[3:5]])
                self.assertEqual(later, comment(reviews(tests=None, security=None), previous=later))
                self.assertEqual(important(text, "security"), important(comment(results, [PROTECTED], text), "security"))

    def test_too_many_blocking_findings_are_cut_with_a_note(self):
        # 위치가 길어서 모두 짧게 줄여도 넘친다. 표에는 폴더를 뺀 이름이 실린다.
        found = [finding(line=n, title=f"지적{n:03}", scenario="긴 설명 " * 200, file="a/" * 50 + "B.java") for n in range(200)]
        results = reviews(tests=result(*found, finding("minor"), changes=[change()]))
        text = comment(results, [PROTECTED])
        self.assertLessEqual(len(text), 65536)

        def notes(written):
            return {line for line in written.splitlines() if re.search("생략|줄였|줄임|제외|잘[렸랐라린]", line)}

        # 덜 중요한 것만 줄인 댓글과 구별할 수 있어야 한다.
        others = [comment(reviews(tests=result(*[finding(severity, scenario="긴 설명 " * 200)] * 100))) for severity in ("blocker", "major", "minor")]
        others.append(comment(reviews(tests=result(detail="설명 " * 40000))))
        self.assertTrue(notes(text) - set().union(*map(notes, others)))
        self.assertEqual(200, int(table(text, "### 분야별 요약")[4][2]))
        self.assertEqual(200, len(table(text, "### 지적 사항")[1:]))
        for heading in ("### 주요 변경", "### 수동 머지 대상 파일"):
            self.assertTrue(section(text, heading))
        self.assertEqual("**[Blocker] 지적000**", field(text, "tests")[0].splitlines()[0])
        self.assertGreater(len(field(text, "tests")), 20)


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
                 "result": json.dumps(result(finding("minor"))), **changes}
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

    def assert_only_unfinished(self, unfinished, text):
        """나머지 분야의 결과와 지적은 그대로 남는다. 지적의 제목은 분야마다 다르다."""
        self.assertEqual([name for key, name in review.NAMES.items() if key == unfinished],
                         [row[0] for row in table(text, "### 분야별 요약")[1:] if row[1] == "미완료"])
        self.assertEqual(1, len(re.findall("^#### .* · 미완료$", text, re.M)))
        for name in review.NAMES:
            expected = [] if name == unfinished else [f"**[Major] {name} 의견**"]
            self.assertEqual(expected, titles(field(text, name)))
        self.assertEqual([f"**[Minor] {name} 작은 의견**" for name in review.NAMES if name != unfinished], titles(minors(text)))

    def opinions(self, **others):
        return {name: {"result": json.dumps(result(finding("major", title=f"{name} 의견"), finding("minor", title=f"{name} 작은 의견"))),
                       **others.get(name, {})} for name in review.NAMES}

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
        self.assertEqual(result(finding("minor")), data)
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
            self.assertEqual(result(finding("minor")), self.ask()[0])

    def test_one_agent_over_the_limit_leaves_the_review_incomplete(self):
        self.plan(self.opinions(security={"holds": True}))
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
        self.assert_only_unfinished("security", self.comments[0])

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
        self.plan(self.opinions(tests={"exit": 1, "says": LEAK}))
        code, shown = self.verify()
        self.assertEqual(2, code)
        self.assertNotIn(LEAK, shown)
        logs = self.kept_logs()  # 검증용 임시 폴더는 이미 지워졌다.
        self.assertEqual(1, len(logs), "로그가 보관되지 않음")
        self.assertEqual(0o600, stat.S_IMODE(logs[0].stat().st_mode))
        line = next(line for line in shown.splitlines() if str(logs[0]) in line)
        self.assertIn(review.NAMES["tests"], line)
        self.assertEqual(1, len(self.comments))
        self.assert_only_unfinished("tests", self.comments[0])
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
                old=(), render_fails=False):
        """repository: Git 명령을 실제로 실행할 폴더. 없으면 바뀐 파일이 없는 것처럼 답한다. old: PR에 이미 있는 댓글의
        (번호, 작성자, 본문). self.edited에는 고쳐 쓴 댓글의 번호가 남고, 새로 썼으면 None이다."""
        self.events, heads, bodies = [], list(heads), [source(body) for body in bodies or [describe()] * 2]
        self.inspect, real = mock.Mock(return_value=results), review.run

        def run(*args, **kwargs):
            if args[0] == "git" and repository:
                return real(*args, **{**kwargs, "cwd": repository})
            text, path = " ".join(args), next((arg for arg in args if arg.startswith("repos/")), "")
            if "/statuses/" in text:
                self.assertIn("target_url=https://example.test/o/r/pull/7", args)
                self.events.append(next(a for a in args if a.startswith("state=")).removeprefix("state="))
                self.description = next(a for a in args if a.startswith("description="))
            elif args[:3] == ("gh", "pr", "view"):
                change = later or {} if len(heads) == 1 else {}
                self.body = bodies.pop(0)
                return json.dumps({**PR, **change, "title": "t", "body": self.body, "headRefOid": heads.pop(0),
                                   "url": "https://example.test/o/r/pull/7"})
            elif "markdown" in args:
                if render_fails:
                    raise review.Stop("변환 실패")
                return rendered(args, kwargs.get("input"), self.body)
            elif args[:3] == ("gh", "api", "user"):
                return ME
            elif sends_input(args):
                if comment_fails:
                    raise review.Stop("댓글 실패")
                edited = re.fullmatch(r"repos/o/r/issues/comments/(\d+)", path)
                self.assertEqual(bool(edited), "PATCH" in args)
                self.assertTrue(edited or path == "repos/o/r/issues/7/comments", path)
                self.edited = edited and int(edited[1])
                self.events.append("comment")
                self.comment = json.loads(kwargs["input"])["body"]
            elif path == "repos/o/r/issues/7/comments":
                return "\n".join(json.dumps(dict(zip(("id", "login", "body"), item))) for item in old)
            return ""

        with mock.patch.multiple(review, run=run, merge_commit=lambda *_: "HEAD", inspect=self.inspect), \
                contextlib.redirect_stdout(io.StringIO()):
            return review.review("7", "https://example.test/o/r")

    def test_comment_is_written_before_the_final_status(self):
        for data, state, description, code in (
                (result(), "success", "통과", 0), (result(changes=[change()]), "success", review.HUMAN, 0),
                (result(finding("major")), "success", review.HUMAN, 0), (result(finding("minor")), "success", "통과", 0),
                (result(finding(), finding("major")), "failure", "수정 필요", 1),
                (result(finding()), "failure", "수정 필요", 1),
                (result(finding(repeated=True)), "failure", "수정 필요", 1), (None, "error", "검증 미완료", 2)):
            self.assertEqual(code, self.execute(reviews(tests=data)))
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
        for data in (result(changes=[change()]), result(finding("major")), result(finding("major", repeated=True))):
            self.execute(reviews(security=data))
            self.assertIn(merge.AI_HUMAN, self.description)
        for data in (result(), result(finding("minor", repeated=True))):
            self.execute(reviews(security=data))
            self.assertNotIn(merge.AI_HUMAN, self.description)

    def test_only_the_review_comment_of_the_current_user_is_continued(self):
        def written(title):
            return comment(reviews(tests=result(finding(title=title))))

        others = [(11, "someone", written("남의 지적")), (12, ME, f"인용: {written('인용한 지적')}")]
        mine = (13, ME, written("남은 지적"))
        for old in ([*others, mine], [mine, *others], [others[1], mine, others[0]]):
            with self.subTest([number for number, *_ in old]):
                self.assertEqual(2, self.execute(reviews(tests=None), old=old))
                self.assertEqual(mine[2], self.inspect.call_args[0][2], "검증자에게 넘긴 직전 결과가 틀림")
                self.assertEqual(["**[Blocker] 남은 지적**"], titles(field(self.comment, "tests", "미완료")))
                self.assertEqual(13, self.edited)
        for old in (others, []):
            self.assertEqual(2, self.execute(reviews(tests=None), old=old))
            self.assertFalse(self.inspect.call_args[0][2])
            self.assertEqual([], field(self.comment, "tests", "미완료"))
            self.assertIsNone(self.edited)

    def test_changed_files_include_the_old_name_of_a_moved_file(self):
        moved, korean = PROTECTED, "src/test/java/com/covia/api/화상Test.java"
        config = {"GIT_CONFIG_GLOBAL": os.devnull, "GIT_CONFIG_NOSYSTEM": "1"}
        with tempfile.TemporaryDirectory() as folder, mock.patch.dict(os.environ, config):
            def git(*args):
                review.run("git", "-c", "user.name=t", "-c", "user.email=t@example.test", "-c", "gc.auto=0",
                           "-c", "maintenance.auto=false", *args, cwd=folder)

            def merged(name, act):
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
            merged("move", lambda: (root / moved).rename(root / ORDINARY))
            self.execute(reviews(), repository=folder)
            self.assertIn(merge.AI_HUMAN, self.description)
            self.assertIn(moved, section(self.comment, "### 수동 머지 대상 파일"))

            (root / korean).parent.mkdir(parents=True)
            merged("korean", lambda: (root / korean).write_text("class B {}\n"))
            self.execute(reviews(), repository=folder)
            self.assertNotIn(merge.AI_HUMAN, self.description, "한글 파일 이름을 잘못 읽음")

    def assert_refused(self, body, *missing):
        """Codex를 실행하지 않고, 빠진 항목만 모두 알린다."""
        with self.assertRaises(review.Stop) as stopped:
            self.execute(reviews(), bodies=[body, body])
        self.inspect.assert_not_called()
        self.assertEqual(["pending", "error"], self.events)
        self.assertEqual(set(missing), {name for name in SECTIONS if name in str(stopped.exception)})

    def test_incomplete_description_is_refused_before_the_review(self):
        names = re.findall("^## (.+)$", TEMPLATE.read_text(encoding="utf-8"), re.M)
        template = "\n\n".join(f"<h2>{name}</h2>" for name in names)
        for body in (None, "", template, f"<details>\n<summary>예시</summary>\n{describe()}\n</details>"):
            with self.subTest(body):
                self.assert_refused(body, *SECTIONS)
        self.assert_refused(describe({"개발 AI가 정한 것": None, "확인한 것": ""}), "개발 AI가 정한 것", "확인한 것")
        self.assert_refused(describe().replace("<h2>변경 사항</h2>", "<h3>변경 사항</h3>"), "변경 사항")
        # 다른 요소 안의 제목은 PR의 항목이 아니다.
        for inside in ("<blockquote>\n{}\n</blockquote>", "<ul>\n<li>\n{}</li>\n</ul>", "<ol>\n<li>\n{}</li>\n</ol>",
                       "<table><tbody><tr><td>\n{}\n</td></tr></tbody></table>", "<section>\n{}\n</section>", "<other>{}</other>"):
            with self.subTest(inside):
                self.assert_refused(inside.format(describe()), *SECTIONS)
        # 코드 블록 안의 제목은 글자다.
        self.assert_refused(describe({"되돌리는 방법": '<pre class="notranslate">## <span>확인한 것</span>\n통과</pre>', "확인한 것": None}),
                            "확인한 것")
        # GitHub은 다른 항목에 단 각주도 본문 맨 뒤로 옮긴다.
        footnotes = ('<section data-footnotes="" class="footnotes"><h2 id="footnote-label" class="sr-only">Footnotes</h2>\n'
                     '<ol>\n<li>\n<p>환경 <a href="#x">↩</a></p>\n</li>\n</ol>\n</section>')
        self.assert_refused(describe({"확인하지 못한 것": footnotes}), "확인하지 못한 것")
        for empty in ("<ol>\n<li></li>\n<li></li>\n</ol>", "<br>\n<p></p>", "<p>\u00a0&nbsp;</p>", "<hr>", "<pre><code>\n</code></pre>",
                      f"<p>{FOOTNOTE}</p>", f"<ul>\n<li>{FOOTNOTE} {FOOTNOTE}</li>\n</ul>",
                      "<h3>테스트</h3>", "<h1>다른 제목</h1>\n<p>글</p>", "<details>\n<summary>Details</summary>\n\n</details>"):
            with self.subTest(empty):
                self.assert_refused(describe({"확인한 것": empty}), "확인한 것")

    def test_complete_description_is_reviewed(self):
        linked = re.sub("<h2>(.+)</h2>", r'<div class="markdown-heading"><h2 class="heading-element">\1</h2>'
                                         r'<a class="anchor" href="#x"><svg><path></path></svg></a></div>', describe())
        reordered = "<p>머리말</p>" + "".join(f"<h2>{name}</h2><p>{text}</p>" for name, text in [("배경", ""), *reversed(SECTIONS.items())])
        after = f"<details>\n<summary>접음</summary>\n<details><summary>안</summary></details>\n<h2>요약</h2>\n</details>\n{describe()}"
        template = "".join(f"<h2>{name}</h2><p>없음</p>" for name in re.findall("^## (.+)$", TEMPLATE.read_text(encoding="utf-8"), re.M))
        written = [describe({"확인한 것": text}) for text in (
            '<ul>\n<li>\n<div class="highlight"><pre class="notranslate">./gradlew <span>test</span></pre></div>\n</li>\n</ul>',
            "<details>\n<summary>로그</summary>\n<p>통과</p>\n</details>", "<h3>테스트</h3>\n<table><tr><td>64</td></tr></table>",
            '<p><code class="notranslate">&lt;details&gt;</code></p>', '<p><a href="x"><img src="x" alt=""></a></p>',
            "<blockquote>\n<h2>검증 결과: 수정 필요</h2>\n</blockquote>\n<p>확인하지 못함</p>",
            '<div align="center"><img src="x"><br></div>',
            '<table><tbody><tr><td>\n<h2>전</h2>\n<p>200</p>\n</td></tr></tbody></table>',
            f"<p>통과{FOOTNOTE}</p>", f"<p>{FOOTNOTE} 통과</p>", f"<p>{FOOTNOTE}</p>\n<p>통과</p>", '<p><a href="x">1</a></p>', "<p><sup>2</sup></p>",
            "<p>줄<br>바꿈</p><hr><ul><li><input type='checkbox'> 글</li></ul>",
            "<ul>\n<li>\n<h1>제목</h1>\n</li>\n</ul>\n<p>글</p>", "<blockquote>\n<h2>결과</h2>\n<p>통과</p>\n</blockquote>")]
        for body in (describe(), template, linked, reordered, after, *written,
                     describe().replace("개발 AI가 정한 것", "개발 <code>AI</code>가 정한 것")):
            with self.subTest(body):
                self.assertEqual(0, self.execute(reviews(), bodies=[body, body]))

    def test_interrupted_review_never_records_success(self):
        for options in ({"later": {"isDraft": True}}, {"later": {"baseRefName": "dev"}}, {"heads": ("abc", "new")},
                        {"bodies": (describe(), describe() + "수정")}, {"comment_fails": True}, {"render_fails": True}):
            with self.assertRaises(review.Stop):
                self.execute(reviews(), **options)
            self.assertEqual(["pending", "error"], self.events)


if __name__ == "__main__":
    unittest.main()

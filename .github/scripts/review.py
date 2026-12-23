#!/usr/bin/env python3
"""PR을 분야별 Codex 에이전트로 검증하고 결과를 PR 댓글과 ai-review 상태로 남긴다.

사용법: python3 .github/scripts/review.py [PR 번호]   (생략하면 현재 브랜치의 PR)
종료 코드: 0 통과, 1 수정 필요, 2 검증을 끝내지 못함

codex와 gh에 로그인된 개발자 컴퓨터에서 실행한다. 결과가 없거나 형식이 틀리면 통과시키지 않는다.
"""
import fcntl
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import threading
import time
from collections import defaultdict
from concurrent.futures import ThreadPoolExecutor
from contextlib import suppress
from html import escape
from html.parser import HTMLParser
from pathlib import Path
from urllib.parse import quote

import merge

CONTEXT = "ai-review"
MARKER = "<!-- covia-ai-review -->"
TIMEOUT = 20 * 60
# .env.local을 내보낸 셸에서 실행해도 DB·메일 비밀번호가 Codex에 전달되지 않게 필요한 것만 넘긴다.
CODEX_ENV = ("PATH", "HOME", "USER", "SHELL", "LANG", "LC_ALL", "TMPDIR", "CODEX_HOME",
             "HTTP_PROXY", "HTTPS_PROXY", "NO_PROXY", "SSL_CERT_FILE")
MAX_COMMENT = 60000
NAMES = {"quality": "코드 품질", "correctness": "정확성·동시성", "security": "보안·인가",
         "tests": "테스트", "design": "설계·API", "database": "DB"}
HUMAN = "통과 · 사람 확인 필요"  # merge.py가 이 문구를 보고 자동 머지를 멈춘다.

SECTIONS = ("요약", "변경 사항", "개발 AI가 정한 것", "되돌리는 방법", "확인한 것", "확인하지 못한 것")
KINDS = {"access": "권한", "data": "데이터", "settings": "설정·비용", "gate": "검증 규칙"}
OWNERS = {"access": "security", "data": "database", "settings": "design", "gate": "design"}
SEVERITIES = ("blocker", "major", "minor")
CATEGORIES = {"decision": "결정할 것", "notice": "알아둘 것", "test": "테스트 제안"}


def object_schema(fields):
    return {"type": "object", "additionalProperties": False, "required": list(fields), "properties": fields}


CHANGE = {"kind": {"type": "string", "enum": list(KINDS)},
          "change": {"type": "string"}, "risk": {"type": "string"},
          "file": {"type": "string"}, "line": {"type": "integer"}}
FINDING = {"severity": {"type": "string", "enum": list(SEVERITIES)},
           "category": {"type": "string", "enum": list(CATEGORIES)},
           "file": {"type": "string"}, "line": {"type": "integer"}, "title": {"type": "string"},
           "scenario": {"type": "string"}, "suggestion": {"type": "string"},
           "impact": {"type": "string"}, "repeated": {"type": "boolean"}}
SCHEMA = object_schema({"summary": {"type": "string"}, "detail": {"type": "string"},
                        "changes": {"type": "array", "items": object_schema(CHANGE)},
                        "findings": {"type": "array", "items": object_schema(FINDING)}})


class Stop(Exception):
    """사용자에게 그대로 보여 줄 중단 사유."""


def run(*args, **kwargs):
    done = subprocess.run(args, capture_output=True, text=True, **kwargs)
    if done.returncode:
        raise Stop(f"{' '.join(args[:3])} 실패: {done.stderr.strip()[:500]}")
    return done.stdout if "-z" in args else done.stdout.strip()


def check_pr(pr):
    # Codex는 이 컴퓨터의 파일을 읽을 수 있다. 외부 포크의 내용은 절대 넘기지 않는다.
    if pr["isCrossRepository"]:
        raise Stop("외부 포크 PR은 이 컴퓨터에서 검증하지 않습니다.")
    if pr["state"] != "OPEN" or pr["isDraft"] or pr["baseRefName"] != "main":
        raise Stop("main을 대상으로 열린, 초안이 아닌 PR만 검증합니다.")


class DescriptionParser(HTMLParser):
    HEADINGS = ("h1", "h2", "h3", "h4", "h5", "h6", "summary")
    VOID = {"area", "base", "br", "col", "embed", "hr", "img", "input", "link", "meta", "param",
            "source", "track", "wbr"}

    def __init__(self):
        super().__init__()
        self.filled = set()
        self.current = None
        self.title = None
        self.stack = []  # div를 제외한 열린 요소와 본문 집계에서 제외할지 여부

    def handle_starttag(self, tag, attrs):
        if tag == "img":
            self.mark_filled()
        if tag == "div" or tag in self.VOID:
            return
        if not self.stack and tag in ("h1", "h2"):
            self.current = None
            self.title = [] if tag == "h2" else None
        footnote = (tag == "section" and "data-footnotes" in dict(attrs)
                    or tag == "a" and "data-footnote-ref" in dict(attrs))
        self.stack.append((tag, tag in self.HEADINGS or footnote))

    def handle_endtag(self, tag):
        if not self.stack or self.stack[-1][0] != tag:
            return
        self.stack.pop()
        if tag == "h2" and not self.stack:
            self.current = "".join(self.title).strip()
            self.title = None

    def handle_data(self, data):
        if self.title is not None:
            self.title.append(data)
        elif any(c.isalnum() for c in data):
            self.mark_filled()

    def mark_filled(self):
        if self.current in SECTIONS and not any(excluded for _, excluded in self.stack):
            self.filled.add(self.current)


def check_description(body):
    payload = json.dumps({"text": body or "", "mode": "gfm"})
    parser = DescriptionParser()
    parser.feed(run("gh", "api", "markdown", "--input", "-", input=payload))
    parser.close()
    missing = [name for name in SECTIONS if name not in parser.filled]
    if missing:
        raise Stop("PR 본문에서 빠졌거나 비어 있는 항목: " + ", ".join(missing))


def parse(text):
    data = json.loads(text)
    if not isinstance(data, dict) or data.keys() != SCHEMA["properties"].keys():
        raise ValueError("결과 형식 오류")
    if not isinstance(data["summary"], str) or not isinstance(data["detail"], str):
        raise ValueError("결과 형식 오류")
    types = {"string": str, "integer": int, "boolean": bool}
    for key, fields in (("changes", CHANGE), ("findings", FINDING)):
        if not isinstance(data[key], list):
            raise ValueError("결과 형식 오류")
        for item in data[key]:
            if not isinstance(item, dict) or item.keys() != fields.keys():
                raise ValueError("항목 형식 오류")
            for name, field in fields.items():
                value = item[name]
                if type(value) is not types[field["type"]] or ("enum" in field and value not in field["enum"]):
                    raise ValueError("항목 값 오류")
    return data


def safe_text(text):
    text = escape(text, quote=False).replace("@", "@\u200b")
    return re.sub(r"([\\|*`\[\]])", r"\\\1", text)


def one_line(text):
    return safe_text(" ".join(text.split()))


def detail_text(text):
    lines = []
    for line in text.strip().splitlines():
        stripped = line.strip()
        # 목록 안에서도 제목, 구분선, 코드 블록이 시작될 수 있다.
        prefix = re.match(r"(?:(?:[-*+]|\d+[.)])\s+)*", stripped)[0]
        content = stripped[len(prefix):]
        value = safe_text(content)
        if content.startswith(("#", "~~~")) or re.fullmatch(r"[-=_ \t]+", content):
            value = "\\" + value
        indent = re.match(r" {0,3}", line)[0] if prefix else ""
        lines.append(indent + " ".join(prefix.split() + [value]))
    return "\n".join(lines)


def code_link(item, base, short=False):
    path, line = item["file"], item["line"]
    label = path.rsplit("/", 1)[-1] if short else path
    return f"[{one_line(label)}:{line}]({base}/{quote(path)}#L{line})"


def previous_findings(previous, name):
    blocks = []
    in_field = copying = False
    for line in (previous or "").splitlines():
        if line == "### Minor 지적":
            break
        if re.match(r"^ {0,3}#{1,6}(?:\s|$)", line):
            in_field = line.startswith(f"#### {name} · ")
            copying = False
        elif in_field:
            if line.startswith("**["):
                copying = line.startswith(("**[Blocker", "**[Major"))
                if copying:
                    blocks.append([])
            if copying:
                blocks[-1].append(line)
    return ["\n".join(block).rstrip("\n") for block in blocks]


def field_status(data):
    if data is None:
        return "미완료"
    if any(f["severity"] == "blocker" for f in data["findings"]):
        return "수정 필요"
    return "통과"


def finding_count(findings, severity):
    items = [item for item in findings if item["severity"] == severity]
    repeated = sum(item["repeated"] for item in items) if severity != "minor" else 0
    return str(len(items)) + (f" (반복 {repeated})" if repeated else "")


def summary_table(results, statuses, carried):
    rows = ["| 분야 | 결과 | Blocker | Major | Minor | 요약 |", "| --- | --- | --- | --- | --- | --- |"]
    for reviewer, name in NAMES.items():
        data = results.get(reviewer)
        if data is None:
            count = len(carried[reviewer])
            summary = "검증이 끝나지 않음" + (f" · 직전 지적 {count}건 남음" if count else "")
            rows.append(f"| {name} | 미완료 | - | - | - | {summary} |")
            continue
        counts = " | ".join(finding_count(data["findings"], severity) for severity in SEVERITIES)
        rows.append(f"| {name} | {statuses[reviewer]} | {counts} | {one_line(data['summary'])} |")
    return "### 분야별 요약\n\n" + "\n".join(rows)


def split_findings(results):
    important, minors = [], []
    majors = defaultdict(set)
    for reviewer in NAMES:
        data = results.get(reviewer)
        if data is None:
            continue
        for item in data["findings"]:
            if item["severity"] == "minor":
                minors.append((reviewer, item))
                continue
            important.append((reviewer, item))
            if item["severity"] == "major":
                majors[item["file"], item["line"]].add(reviewer)
    return important, minors, majors


def finding_group(item, majors):
    if item["severity"] == "blocker":
        return "고칠 것"
    if len(majors[item["file"], item["line"]]) > 1:
        return CATEGORIES["decision"]
    return CATEGORIES[item["category"]]


def finding_label(item):
    label = item["severity"].capitalize()
    if item["severity"] != "minor" and item["repeated"]:
        label += " · 반복"
    return label


def finding_table(findings, majors, base):
    groups = {group: [] for group in ("고칠 것", *CATEGORIES.values())}
    for reviewer, item in findings:
        group = finding_group(item, majors)
        groups[group].append(f"| {group} | {finding_label(item)} | {NAMES[reviewer]} | {one_line(item['title'])} "
                             f"| {code_link(item, base, short=True)} |")
    rows = ["| 구분 | 등급 | 분야 | 내용 | 위치 |", "| --- | --- | --- | --- | --- |"]
    for group in groups.values():
        rows.extend(group)
    return "### 지적 사항\n\n" + "\n".join(rows)


def split_changes(results):
    sources = {}
    changes = []
    for reviewer in NAMES:
        data = results.get(reviewer)
        if data is None:
            continue
        for item in data["changes"]:
            kind = item["kind"]
            if kind not in sources or reviewer == OWNERS[kind]:
                sources[kind] = reviewer
            changes.append((reviewer, item))

    selected, others = [], {reviewer: [] for reviewer in NAMES}
    for reviewer, item in changes:
        if sources[item["kind"]] == reviewer:
            selected.append(item)
        else:
            others[reviewer].append(item)
    return selected, others


def change_table(changes, base):
    rows = ["| 분류 | 바뀐 내용 | 잘못되면 생기는 일 | 위치 |", "| --- | --- | --- | --- |"]
    for item in changes:
        rows.append(f"| {KINDS[item['kind']]} | {one_line(item['change'])} | {one_line(item['risk'])} "
                    f"| {code_link(item, base, short=True)} |")
    return "### 주요 변경\n\n" + "\n".join(rows)


def finding_text(item, base, first=""):
    return (f"**[{finding_label(item)}] {one_line(item['title'])}**\n\n"
            f"{first}"
            f"- 위치: {code_link(item, base)}\n"
            f"- 영향: {one_line(item['impact'])}\n"
            f"- 문제: {one_line(item['scenario'])}\n"
            f"- 제안: {one_line(item['suggestion'])}")


def change_text(item, base):
    return (f"**[주요 변경] {one_line(item['change'])}**\n\n"
            f"- 분류: {KINDS[item['kind']]}\n"
            f"- 위치: {code_link(item, base)}\n"
            f"- 잘못되면 생기는 일: {one_line(item['risk'])}")


def detail_blocks(results, statuses, carried, others, majors, base):
    order = ("수정 필요", "미완료", "통과")
    for reviewer in sorted(NAMES, key=lambda r: order.index(statuses[r])):
        yield "heading", f"#### {NAMES[reviewer]} · {statuses[reviewer]}"
        data = results.get(reviewer)
        if data is None:
            yield "missing", "이번 검증이 끝나지 않았습니다."
            for index, block in enumerate(carried[reviewer]):
                severity = "blocker" if block.startswith("**[Blocker") else "major"
                prefix = "직전 검증에서 남은 지적:\n\n" if index == 0 else ""
                yield severity, prefix + block
            continue

        if data["detail"].strip():
            yield "detail", detail_text(data["detail"])
        for severity in ("blocker", "major"):
            for item in data["findings"]:
                if item["severity"] == severity:
                    first = f"- 구분: {finding_group(item, majors)}\n" if severity == "major" else ""
                    yield severity, finding_text(item, base, first)
        for item in others[reviewer]:
            yield "change", change_text(item, base)


def trim_details(blocks, excess):
    for category in ("detail", "change", "major", "blocker"):
        for i in reversed(range(len(blocks))):
            if excess <= 0:
                return excess
            kind, text = blocks[i]
            if kind != category:
                continue
            if kind in ("detail", "change"):
                excess -= len(text) + 2
                blocks[i] = (kind, "")
            else:
                # 다음 검증이 미완료일 때 이 댓글에서 지적을 다시 읽는다.
                short = text.partition("\n- 영향:")[0]
                excess -= len(text) - len(short)
                blocks[i] = (kind, short)
    return excess


def format_comment(top, blocks, minors):
    heading = "\n\n### 상세 설명"
    start = "\n\n".join(top) + heading
    opening = f"### Minor 지적\n\n<details><summary>{len(minors)}건</summary>"
    closing = "</details>"
    wrapper = len(opening) + len(closing) + 4
    excess = len(start) + sum(len(text) + 2 for _, text in blocks) - MAX_COMMENT
    if minors:
        excess += wrapper + sum(len(text) + 2 for text in minors)
    if excess > 0:
        note = "길이 제한으로 일부 내용을 생략했습니다."
        excess += len(note) + 2
        while minors and excess > 0:
            excess -= len(minors.pop()) + 2
            if not minors:
                excess -= wrapper
        if trim_details(blocks, excess) > 0:
            note = "길이 제한으로 상세 설명의 뒷부분을 잘랐습니다."
        if len(start) + len(note) + 2 > MAX_COMMENT:
            end = heading + "\n\n길이 제한으로 요약 일부와 상세 설명을 생략했습니다."
            return start[:MAX_COMMENT - len(end)].rsplit("\n", 1)[0].rstrip() + end
        start += "\n\n" + note
    parts = [start] + [text for _, text in blocks if text]
    if minors:
        parts.extend([opening, *minors, closing])
    return "\n\n".join(parts)[:MAX_COMMENT]


def render(results, sha, repo_url, files, previous):
    """(상태, 수동 머지 여부, 댓글 본문)을 반환한다."""
    statuses = {r: field_status(results.get(r)) for r in NAMES}
    carried = {r: previous_findings(previous, NAMES[r]) for r in NAMES if statuses[r] == "미완료"}
    if "미완료" in statuses.values():
        state, title = "error", "미완료"
    elif "수정 필요" in statuses.values():
        state, title = "failure", "수정 필요"
    else:
        state, title = "success", "통과"

    base = f"{repo_url}/blob/{sha}"
    findings, minors, majors = split_findings(results)
    changes, others = split_changes(results)
    protected = merge.needs_human({"filename": name} for name in files)
    manual = bool(majors or any(carried.values()) or changes or protected)
    top = [f"{MARKER}\n## 검증 결과: {title}",
           f"기준 커밋 `{sha[:7]}` · Codex · {'수동' if manual else '자동'} 머지 대상",
           summary_table(results, statuses, carried)]
    if findings:
        top.append(finding_table(findings, majors, base))
    if changes:
        top.append(change_table(changes, base))
    if protected:
        top.append("### 수동 머지 대상 파일\n\n" + merge.file_list(protected))
    blocks = list(detail_blocks(results, statuses, carried, others, majors, base))
    folded = [finding_text(item, base, f"- 분야: {NAMES[r]}\n") for r, item in minors]
    return state, manual, format_comment(top, blocks, folded)


def merge_commit(number, head):
    """main과 PR을 합친 커밋을 가져온다. GitHub이 새 푸시를 반영할 때까지 잠시 기다린다."""
    reason = waiting = "GitHub이 최신 커밋을 아직 반영하지 않았습니다."
    for _ in range(12):
        try:
            run("git", "fetch", "-q", "origin", f"refs/pull/{number}/merge")
            commit, _base, merged = run("git", "rev-list", "--parents", "-n1", "FETCH_HEAD").split()
            if merged == head:
                return commit
            reason = waiting
        except Stop as error:
            reason = str(error)
        time.sleep(5)
    raise Stop(f"PR과 main을 합친 커밋을 가져오지 못했습니다. ({reason})")


def snapshot(commit, pr, previous, folder):
    """Git 기록과 무관한 읽기용 사본을 만든다. 개발 중인 작업 폴더는 건드리지 않는다."""
    archive = subprocess.Popen(["git", "archive", commit], stdout=subprocess.PIPE)
    subprocess.run(["tar", "-x", "-C", str(folder)], stdin=archive.stdout, check=True)
    archive.stdout.close()
    if archive.wait():
        raise Stop("검증용 사본을 만들지 못했습니다.")
    review = folder / ".review"
    review.mkdir()
    (review / "pr.diff").write_text(run("git", "diff", f"{commit}^1", commit), encoding="utf-8")
    (review / "pr.md").write_text(f"# {pr['title']}\n\n{pr['body']}\n", encoding="utf-8")
    (review / "previous.md").write_text(previous or "이전 검증 없음\n", encoding="utf-8")


def ask_codex(reviewer, folder, output, cancelled=None):
    prompt = ("이 Pull Request를 검증하세요. 먼저 아래 두 파일을 읽고 그대로 따르세요.\n"
              f"1. .github/review/common.md\n2. .github/review/{reviewer}.md\n")
    result, log = output / f"{reviewer}.json", output / f"{reviewer}.log"
    started = time.time()
    env = {k: v for k, v in os.environ.items() if k in CODEX_ENV}
    command = ["codex", "exec", "--sandbox", "read-only", "--ephemeral", "--ignore-user-config",
               "--ignore-rules", "--skip-git-repo-check", "-c", 'model_reasoning_effort="high"',
               "-C", str(folder), "--output-schema", str(output / "schema.json"), "-o", str(result), "-"]
    try:
        with log.open("w") as stream:
            agent = subprocess.Popen(command, stdin=subprocess.PIPE, text=True, stdout=stream,
                                     stderr=subprocess.STDOUT, env=env)
            try:
                with agent.stdin:
                    agent.stdin.write(prompt)
                # macOS에서는 잠자는 동안 wait의 제한 시간이 흐르지 않는다.
                while True:
                    remaining = started + TIMEOUT - time.time()
                    if remaining <= 0:
                        raise subprocess.TimeoutExpired(command, TIMEOUT)
                    if agent.returncode is not None:
                        break
                    if cancelled and cancelled.is_set():
                        return None
                    with suppress(subprocess.TimeoutExpired):
                        agent.wait(timeout=min(0.25, remaining))
            finally:
                if agent.returncode is None:
                    agent.kill()
                    agent.wait()
            if agent.returncode:
                raise subprocess.CalledProcessError(agent.returncode, command)
        data = parse(result.read_text(encoding="utf-8"))
    except (subprocess.SubprocessError, OSError, ValueError, KeyError, TypeError) as error:
        message = f"  ✗ {NAMES[reviewer]}: {type(error).__name__}"
        with suppress(OSError):
            with log.open("rb") as source, tempfile.NamedTemporaryFile(
                    prefix=f"covia-{reviewer}-", suffix=".log", delete=False) as saved:
                shutil.copyfileobj(source, saved)
            message += f" · {saved.name}"
        print(message, flush=True)
        return None
    print(f"  ✓ {NAMES[reviewer]}: 지적 {len(data['findings'])}개, {time.time() - started:.0f}초", flush=True)
    return data


def main(number=None):
    number = number or run("gh", "pr", "view", "--json", "number", "-q", ".number")
    repo_url = run("gh", "repo", "view", "--json", "url", "-q", ".url")
    # 같은 PR의 검증이 겹치면 늦게 끝난 쪽이 최신 결과를 덮어쓴다. 한 번에 하나만 실행한다.
    name = re.sub(r"\W+", "-", f"{repo_url}-{int(number)}")
    with open(Path(tempfile.gettempdir(), f"covia-review-{name}.lock"), "w") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        awake = None
        if sys.platform == "darwin":
            with suppress(OSError):
                awake = subprocess.Popen(["caffeinate", "-i", "-w", str(os.getpid())])
        try:
            return review(str(int(number)), repo_url)
        finally:
            if awake:
                awake.kill()
                awake.wait()


def review(number, repo_url):
    fields = "title,body,state,isDraft,isCrossRepository,headRefOid,baseRefName,url"
    pr = json.loads(run("gh", "pr", "view", number, "--json", fields))
    check_pr(pr)
    sha, api = pr["headRefOid"], "repos/" + "/".join(repo_url.split("/")[-2:])

    def status(state, text):
        run("gh", "api", f"{api}/statuses/{sha}", "-f", f"state={state}", "-f", f"context={CONTEXT}",
            "-f", f"description={text}", "-f", f"target_url={pr['url']}", "--silent")

    status("pending", "Codex 검증 중")
    try:
        check_description(pr["body"])
        me = run("gh", "api", "user", "-q", ".login")
        found = [json.loads(line) for line in run(
            "gh", "api", "--paginate", f"{api}/issues/{number}/comments",
            "--jq", ".[] | {id, body, login: .user.login}").splitlines()]
        comment = next((c for c in found if c["login"] == me and c["body"].startswith(MARKER)), None)
        previous = comment and comment["body"]
        commit = merge_commit(number, sha)
        paths = run("git", "diff", "--name-only", "--no-renames", "-z", f"{commit}^1", commit)
        files = paths.rstrip("\0").split("\0") if paths else []
        results = inspect(pr, commit, previous)
        state, human, body = render(results, sha, repo_url, files, previous)
        now = json.loads(run("gh", "pr", "view", number, "--json", fields))
        check_pr(now)
        if any(now[key] != pr[key] for key in ("headRefOid", "title", "body")):
            raise Stop("검증 중에 커밋이나 PR 설명이 바뀌었습니다.")
        # 댓글을 먼저 남긴다. success 상태가 기록되면 바로 머지될 수 있다.
        target = (["-X", "PATCH", f"{api}/issues/comments/{comment['id']}"] if comment
                  else [f"{api}/issues/{number}/comments"])
        run("gh", "api", *target, "--input", "-", "--silent", input=json.dumps({"body": body}))
        status(state, {"success": HUMAN if human else "통과", "failure": "수정 필요", "error": "검증 미완료"}[state])
    except BaseException:
        status("error", "검증을 끝내지 못함")
        raise
    print("\n" + body)
    return {"success": 0, "failure": 1, "error": 2}[state]


def inspect(pr, commit, previous):
    with tempfile.TemporaryDirectory(prefix="covia-review-") as temp:
        folder, output = Path(temp, "code"), Path(temp, "result")
        folder.mkdir()
        output.mkdir()
        snapshot(commit, pr, previous, folder)
        (output / "schema.json").write_text(json.dumps(SCHEMA), encoding="utf-8")
        print(f"{pr['url']} {pr['headRefOid'][:7]}: 검증 시작", flush=True)
        cancelled = threading.Event()
        with ThreadPoolExecutor(len(NAMES)) as pool:
            try:
                return dict(zip(NAMES, pool.map(lambda r: ask_codex(r, folder, output, cancelled), NAMES)))
            finally:
                # Ctrl+C는 주 스레드에만 전달된다. 작업 스레드가 끝나기를 기다리기 전에 알린다.
                cancelled.set()


if __name__ == "__main__":
    try:
        sys.exit(main(*sys.argv[1:2]))
    except (Stop, OSError, ValueError, subprocess.SubprocessError) as stop:
        print(f"검증 중단: {stop}", file=sys.stderr)
        sys.exit(2)

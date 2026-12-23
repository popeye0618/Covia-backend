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
from concurrent.futures import ThreadPoolExecutor
from contextlib import suppress
from html import escape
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

SECTIONS = ("한 줄 요약", "달라지는 점", "결정할 것", "되돌리는 방법", "확인한 것", "확인하지 못한 것")
OWNERS = {"access": "security", "data": "database", "settings": "design", "gate": "security"}


def object_schema(fields):
    return {"type": "object", "additionalProperties": False, "required": list(fields), "properties": fields}


QUESTION = {"kind": {"type": "string", "enum": list(OWNERS)},
            "question": {"type": "string"}, "risk": {"type": "string"},
            "file": {"type": "string"}, "line": {"type": "integer"}}
FINDING = {"severity": {"type": "string", "enum": ["blocking", "advisory"]},
           "file": {"type": "string"}, "line": {"type": "integer"}, "title": {"type": "string"},
           "scenario": {"type": "string"}, "suggestion": {"type": "string"},
           "impact": {"type": "string"}, "repeated": {"type": "boolean"}}
SCHEMA = object_schema({"summary": {"type": "string"},
                        "needs_human": {"type": "array", "items": object_schema(QUESTION)},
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


def pr_sections(body):
    text = re.sub(r"<!--.*?(?:-->|\Z)", "", body, flags=re.S)
    sections = {name: [] for name in SECTIONS}
    current = None
    for line in text.splitlines():
        if line.startswith("## "):
            current = sections.get(line[3:].strip())
        elif line.lstrip().startswith("<details"):
            current = None
        elif current is not None:
            current.append(line)
    return {name: "\n".join(lines).strip() for name, lines in sections.items()}


def check_description(body):
    missing = [name for name, text in pr_sections(body).items() if not text]
    if missing:
        raise Stop("PR 본문에서 다음 항목을 채워 주세요. " + ", ".join(missing))


def parse(text):
    data = json.loads(text)
    if not isinstance(data, dict) or data.keys() != SCHEMA["properties"].keys():
        raise ValueError("결과 형식 오류")
    if not isinstance(data["summary"], str):
        raise ValueError("결과 형식 오류")
    types = {"string": str, "integer": int, "boolean": bool}
    for key, fields in (("needs_human", QUESTION), ("findings", FINDING)):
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
    return escape(text, quote=False).replace("@", "@\u200b")


def one_line(text):
    return safe_text(" ".join(text.split()))


def pr_text(text):
    lines = []
    for line in text[:3000].splitlines():
        line = line.strip()
        # 목록 안에서도 제목이나 코드 블록이 시작될 수 있다.
        content = re.sub(r"^(?:(?:[-*+]|\d+[.)])\s+)+", "", line)
        if content.startswith(("#", "```", "~~~")) or re.fullmatch(r"[-=*_ \t]+", content):
            line = "\\" + line
        lines.append(safe_text(line))
    if len(text) > 3000:
        lines.append("나머지 내용은 PR 본문에서 확인해 주세요.")
    return "\n".join(lines)


def optional_text(text):
    return "" if re.fullmatch(r"(?:[-*+]\s+)?없음\.?", text) else pr_text(text)


def code_link(item, base):
    path, line = item["file"], item["line"]
    return f"[`{one_line(path)}:{line}`]({base}/{quote(path)}#L{line})"


def simple_document(name):
    return (name.endswith(".md") and not name.startswith(".github/")
            and Path(name).name not in ("AGENTS.md", "CLAUDE.md"))


def verdict(missing, blocking, human, paths_only, documents):
    if missing:
        return "error", "⚪ 다시 검증 필요", "지금 하실 일은 없습니다. 개발 AI가 검증을 다시 실행해야 합니다."
    if any(f["repeated"] for _, f in blocking):
        return "failure", "🟠 결정 필요", "반복된 지적이 맞는지 판단해 개발 AI에게 알려 주세요."
    if blocking:
        return "failure", "🔴 수정 중", "지금 하실 일은 없습니다. 개발 AI가 문제를 고친 뒤 다시 검증합니다."
    if not human:
        return "success", "🟢 자동 머지", "따로 하실 일은 없습니다. GitHub 검사를 모두 통과하면 자동으로 머지됩니다."

    action = "아래 내용을 확인해 주세요."
    if paths_only:
        action = ("PR 설명이 의도와 맞는지 확인해 주세요." if documents else
                  "무엇이 바뀌었는지 개발 AI에게 확인해 주세요.")
    return "success", "🟡 확인 후 머지", (
        action + " 문제가 없으면 GitHub 검사를 모두 통과한 뒤 머지해 주세요. 문제가 있으면 개발 AI에게 알려 주세요.")


def select_questions(questions):
    groups = {}
    for reviewer, question in questions:
        groups.setdefault(question["kind"], []).append((reviewer, question))
    selected, others = [], []
    for kind, group in groups.items():
        index = next((i for i, (reviewer, _) in enumerate(group) if reviewer == OWNERS[kind]), 0)
        selected.append(group.pop(index))
        others.extend(group)
    return selected, others


def question_list(questions, base):
    return "\n".join(f"- {one_line(q['question'])}\n"
                     f"  - 문제가 되면: {one_line(q['risk'])}\n"
                     f"  - {code_link(q, base)} · {NAMES[reviewer]}" for reviewer, q in questions)


def problems(blocking):
    groups = {}
    for reviewer, finding in blocking:
        key = finding["file"], finding["line"]
        groups.setdefault(key, []).append((reviewer, finding))

    def repeated(group):
        return any(f["repeated"] for _, f in group)

    lines = [f"### 고칠 문제 {len(groups)}개", ""]
    for group in sorted(groups.values(), key=repeated, reverse=True)[:20]:
        names = ", ".join(dict.fromkeys(NAMES[r] for r, _ in group))
        impacts = " ".join(dict.fromkeys(one_line(f["impact"]) for _, f in group))
        prefix = "(반복) " if repeated(group) else ""
        lines.append(f"- {prefix}{impacts} · {names}")
    if len(groups) > 20:
        lines.append(f"- 그 외 {len(groups) - 20}개")
    return "\n".join(lines)


def finding_list(heading, findings, base):
    lines = [f"### {heading} ({len(findings)})", ""]
    for reviewer, f in findings:
        lines.append(f"- **{one_line(f['title'])}** · {NAMES[reviewer]} · {code_link(f, base)}\n"
                     f"  - 영향: {one_line(f['impact'])}\n"
                     f"  - 문제: {one_line(f['scenario'])}\n"
                     f"  - 제안: {one_line(f['suggestion'])}")
    return "\n".join(lines)


def previous_problems(previous):
    lines = []
    copying = False
    for line in (previous or "").splitlines():
        if re.match(r"\s*(?:#{1,6}\s|</?details\b|기준 커밋)", line):
            copying = bool(re.fullmatch(r"### (?:직전 검증의 )?머지 전 수정(?: \(\d+\))?\s*", line))
        elif copying:
            lines.append(line)
    return "\n".join(lines).strip("\n")


def technical_details(blocking, carried, questions, protected, advisory, summaries, base):
    sections = []
    if blocking:
        sections.append(finding_list("머지 전 수정", blocking, base))
    if carried:
        sections.append("### 직전 검증의 머지 전 수정\n\n" + carried)
    if questions:
        sections.append("### 다른 확인 질문\n\n" + question_list(questions, base))
    if protected:
        sections.append("### 사람이 머지해야 하는 파일\n\n" + merge.file_list(protected, 50))
    if advisory:
        sections.append(finding_list("참고 의견", advisory, base))
    if summaries:
        sections.append("### 검증 요약\n\n" + "\n".join(summaries))
    return "\n\n".join(sections)


def format_comment(intro, focus, unchecked, details, sha):
    start = MARKER + "\n" + "\n\n".join(intro) + "\n\n"
    fold = "<details><summary>기술 상세</summary>\n\n"
    if unchecked:
        fold = f"### 확인하지 못한 것\n\n{unchecked}\n\n" + fold
    end = f"\n\n기준 커밋 `{sha[:7]}` · Codex\n\n</details>"
    available = MAX_COMMENT - len(start) - len(fold) - len(end)
    note = "\n\n…(일부 내용 생략)"
    if focus:
        focus += "\n\n"
    if len(focus) > available:
        focus = focus[:available - len(note) - 2] + note + "\n\n"
    available -= len(focus)
    if len(details) > available:
        details = details[:available - len(note)].rsplit("\n", 1)[0] + note if available > len(note) else ""
    return start + focus + fold + details + end


def collect_results(results):
    missing, blocking, advisory, questions, summaries = [], [], [], [], []
    for reviewer, name in NAMES.items():
        if results and reviewer not in results:
            continue
        data = results.get(reviewer)
        if data is None:
            missing.append(name)
            continue
        summaries.append(f"- **{name}:** {one_line(data['summary'])}")
        questions.extend((reviewer, q) for q in data["needs_human"])
        for finding in data["findings"]:
            target = blocking if finding["severity"] == "blocking" else advisory
            target.append((reviewer, finding))
    return missing, blocking, advisory, questions, summaries


def render(results, sha, repo_url, pr_body, files, previous):
    """(상태, 사람 확인 여부, 댓글 본문)을 반환한다."""
    sections = pr_sections(pr_body)
    decision = optional_text(sections["결정할 것"])
    unchecked = optional_text(sections["확인하지 못한 것"])
    protected = merge.needs_human({"filename": name} for name in files)
    base = f"{repo_url}/blob/{sha}"
    missing, blocking, advisory, questions, summaries = collect_results(results)

    human = bool(decision or questions or protected)
    paths_only = bool(protected) and not (decision or questions)
    documents = paths_only and all(simple_document(name) for name in files)
    state, title, action = verdict(missing, blocking, human, paths_only, documents)
    intro = [f"## {title}", pr_text(sections["한 줄 요약"]), f"**하실 일:** {action}"]
    focus = ""
    if missing:
        focus = "검증을 마치지 못한 분야는 " + ", ".join(missing) + "입니다."
    elif blocking:
        focus = problems(blocking)
    elif human:
        if decision:
            intro.append("### 결정할 것\n\n" + decision)
        if questions:
            selected, questions = select_questions(questions)
            focus = f"### 확인할 것 {len(selected)}개\n\n" + question_list(selected, base)
            if questions:
                focus += f"\n\n기술 상세에 다른 질문이 {len(questions)}개 더 있습니다."
        elif paths_only:
            intro.append("문서만 바뀌어 코드를 볼 필요가 없습니다." if documents else
                         "아래 파일은 직접 확인이 필요하지만 검증자가 질문을 남기지 않았습니다.")
            focus = merge.file_list(protected, 10)

    carried = previous_problems(previous) if missing else ""
    details = technical_details(blocking, carried, questions, protected, advisory, summaries, base)
    return state, state == "success" and human, format_comment(intro, focus, unchecked, details, sha)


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
    raise Stop(f"PR과 main을 합친 커밋을 가져오지 못했습니다. 충돌이 있는지도 확인하세요. ({reason})")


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
        state, human, body = render(results, sha, repo_url, pr["body"], files, previous)
        now = json.loads(run("gh", "pr", "view", number, "--json", fields))
        check_pr(now)
        if any(now[key] != pr[key] for key in ("headRefOid", "title", "body")):
            raise Stop("검증 중에 커밋이나 PR 설명이 바뀌었습니다. 다시 실행하세요.")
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

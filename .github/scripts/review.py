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
from pathlib import Path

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

FINDING = {"severity": {"type": "string", "enum": ["blocking", "advisory"]},
           "file": {"type": "string"}, "line": {"type": "integer"}, "title": {"type": "string"},
           "scenario": {"type": "string"}, "suggestion": {"type": "string"}}
SCHEMA = {"type": "object", "additionalProperties": False, "required": ["summary", "needs_human", "findings"],
          "properties": {"summary": {"type": "string"}, "needs_human": {"type": "string"},
                         "findings": {"type": "array", "items": {
                             "type": "object", "additionalProperties": False,
                             "required": list(FINDING), "properties": FINDING}}}}


class Stop(Exception):
    """사용자에게 그대로 보여 줄 중단 사유."""


def run(*args, **kwargs):
    done = subprocess.run(args, capture_output=True, text=True, **kwargs)
    if done.returncode:
        raise Stop(f"{' '.join(args[:3])} 실패: {done.stderr.strip()[:500]}")
    return done.stdout.strip()


def check_pr(pr):
    # Codex는 이 컴퓨터의 파일을 읽을 수 있다. 외부 포크의 내용은 절대 넘기지 않는다.
    if pr["isCrossRepository"]:
        raise Stop("외부 포크 PR은 이 컴퓨터에서 검증하지 않습니다.")
    if pr["state"] != "OPEN" or pr["isDraft"] or pr["baseRefName"] != "main":
        raise Stop("main을 대상으로 열린, 초안이 아닌 PR만 검증합니다.")


def parse(text):
    data = json.loads(text)
    if not isinstance(data["summary"], str) or not isinstance(data["needs_human"], str) \
            or not isinstance(data["findings"], list):
        raise ValueError("결과 형식 오류")
    for finding in data["findings"]:
        if finding["severity"] not in ("blocking", "advisory") or type(finding["line"]) is not int \
                or any(not isinstance(finding[key], str) for key in FINDING if key != "line"):
            raise ValueError("지적 형식 오류")
    return data


def one_line(text):
    # 멘션 알림과 HTML 주석이 댓글에 섞이지 않게 한다.
    return re.sub(r"\s+", " ", str(text)).replace("@", "@\u200b").replace("<!--", "&lt;!--").strip()


def render(results, sha, repo_url):
    """results: {검증자: 결과 dict 또는 None(결과 없음)}. (상태, 사람 확인 여부, 댓글 본문)을 반환한다."""
    missing, blocking, advisory, summaries, human = [], [], [], [], []
    for reviewer, data in results.items():
        name = NAMES[reviewer]
        if data is None:
            missing.append(f"- {name} 검증이 끝나지 않음")
            continue
        summaries.append(f"- **{name}:** {one_line(data['summary'])}")
        if data["needs_human"].strip():
            human.append(f"- {one_line(data['needs_human'])} · {name}")
        for f in data["findings"]:
            link = f"{repo_url}/blob/{sha}/{f['file']}#L{f['line']}"
            (blocking if f["severity"] == "blocking" else advisory).append(
                f"- **{one_line(f['title'])}** · {name}\n"
                f"  [`{f['file']}:{f['line']}`]({link})\n"
                f"  - 문제: {one_line(f['scenario'])}\n"
                f"  - 제안: {one_line(f['suggestion'])}\n")

    state = "error" if missing or not results else "failure" if blocking else "success"
    title = {"success": "## ✅ AI 검증 통과", "failure": "## ❌ 수정 필요", "error": "## ⚠️ 검증 미완료"}[state]
    lines = [MARKER, title, f"기준 커밋 `{sha[:7]}` · Codex", ""]
    if missing:
        lines += [*missing, ""]
    if blocking:
        lines += [f"### 머지 전 수정 ({len(blocking)})", *blocking]
    if human:
        lines += ["### 사람이 확인하고 머지할 이유", *human, ""]
    if advisory:
        lines += [f"<details><summary>참고 의견 {len(advisory)}개 (머지를 막지 않음)</summary>", "",
                  *advisory, "</details>", ""]
    if summaries:
        lines += ["### 검증 요약", *summaries]
    body = "\n".join(lines)
    return state, bool(human), body if len(body) <= MAX_COMMENT else body[:MAX_COMMENT] + "\n\n…(생략됨)"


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
        me = run("gh", "api", "user", "-q", ".login")
        found = [json.loads(line) for line in run(
            "gh", "api", "--paginate", f"{api}/issues/{number}/comments",
            "--jq", ".[] | {id, body, login: .user.login}").splitlines()]
        comment = next((c for c in found if c["login"] == me and c["body"].startswith(MARKER)), None)
        results = inspect(pr, merge_commit(number, sha), comment and comment["body"])
        state, human, body = render(results, sha, repo_url)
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

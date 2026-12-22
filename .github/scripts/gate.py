"""CI와 AI 검증 결과를 모아 머지 가능 여부를 판정하고 PR 댓글 본문을 만든다.

결과가 없거나 형식이 틀리면 통과가 아니라 차단으로 처리한다.
사용법: gate.py <검증 결과 폴더> <댓글 출력 파일>
"""
import json
import os
import re
import sys
from pathlib import Path

NAMES = {"correctness": "정확성·동시성", "security": "보안·인가",
         "design": "설계·테스트", "database": "DB"}
MAX_COMMENT = 60000


def load(path):
    data = json.loads(path.read_text(encoding="utf-8"))
    for finding in data["findings"]:
        if finding["severity"] not in ("blocking", "advisory"):
            raise ValueError("알 수 없는 심각도")
        for key in ("file", "line", "title", "scenario", "suggestion"):
            finding[key]
    return data


def one_line(text):
    # 멘션 알림과 HTML 주석이 댓글에 섞이지 않게 한다.
    return re.sub(r"\s+", " ", str(text)).replace("@", "@\u200b").replace("<!--", "&lt;!--").strip()


def render(finding, reviewer, repo, sha):
    link = f"{repo}/blob/{sha}/{finding['file']}#L{finding['line']}"
    return (f"- **{one_line(finding['title'])}** · {NAMES.get(reviewer, reviewer)}\n"
            f"  [`{finding['file']}:{finding['line']}`]({link})\n"
            f"  - 문제: {one_line(finding['scenario'])}\n"
            f"  - 제안: {one_line(finding['suggestion'])}\n")


def main(results, output):
    env = os.environ
    run, repo, sha = env["RUN_URL"], env["REPO_URL"], env["HEAD_SHA"]
    problems, blocking, advisory, summaries = [], [], [], []

    if env["TEST_RESULT"] != "success":
        problems.append(f"빌드·테스트 실패 ({env['TEST_RESULT']})")
    if env["SECRETS_RESULT"] != "success":
        problems.append(f"비밀값 검사 실패 ({env['SECRETS_RESULT']})")

    if not problems:
        expected = json.loads(env.get("REVIEWERS") or "[]")
        if not expected:
            problems.append("실행할 AI 검증 목록이 없음")
        for reviewer in expected:
            name = NAMES.get(reviewer, reviewer)
            try:
                data = load(Path(results) / f"{reviewer}.json")
            except (OSError, ValueError, KeyError, TypeError):
                problems.append(f"{name} 검증 결과를 받지 못함")
                continue
            summaries.append(f"- **{name}:** {one_line(data.get('summary', ''))}")
            for finding in data["findings"]:
                target = blocking if finding["severity"] == "blocking" else advisory
                target.append(render(finding, reviewer, repo, sha))

    passed = not problems and not blocking
    lines = ["<!-- covia-gate -->",
             "## ✅ 검증 통과" if passed else "## ❌ 수정 필요",
             f"기준 커밋 `{sha[:7]}` · [실행 기록]({run})", ""]
    if problems:
        lines += ["### 완료되지 않은 검사", *[f"- {p}" for p in problems], ""]
    if blocking:
        lines += [f"### 머지 전 수정 ({len(blocking)})", *blocking]
    if advisory:
        lines += [f"<details><summary>참고 의견 {len(advisory)}개 (머지를 막지 않음)</summary>", "",
                  *advisory, "</details>", ""]
    if summaries:
        lines += ["### 검증 요약", *summaries]
    body = "\n".join(lines)
    if len(body) > MAX_COMMENT:
        body = body[:MAX_COMMENT] + f"\n\n…(생략됨, [실행 기록]({run}) 참고)"
    Path(output).write_text(body + "\n", encoding="utf-8")
    print(body)
    return 0 if passed else 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1], sys.argv[2]))

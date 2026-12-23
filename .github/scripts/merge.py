"""CI와 AI 검증이 모두 통과한 PR을 머지하거나 사람에게 넘긴다. merge.yml이 main의 코드로 실행한다."""
import json
import os
import re
import subprocess
import sys
from html import escape

MARKER = "<!-- covia-merge -->"
# 여기에 맞는 파일만 자동 머지한다. 새로운 위치의 파일은 기본으로 사람이 확인한다.
AUTO = re.compile(r"^src/test/|^src/main/resources/templates/|^src/main/java/com/covia/api/(?!auth/|user/)[^/]+/")
# 허용된 위치 안에서도 이름으로 알 수 있는 인증·설정·마이그레이션은 사람이 확인한다.
# 이름에 드러나지 않는 변경은 AI 검증자가 코드를 읽고 판단해 ai-review 상태에 남긴다.
PROTECTED = re.compile(r"^src/main/.*(/login/|/config/|migration|Auth|Login|Guest|Password|Security|Config)")
AI_HUMAN = "사람 확인"
DELETE_BRANCH = """
mutation($repo: ID!, $name: GitRefname!, $before: GitObjectID!, $after: GitObjectID!) {
  updateRefs(input: {
    repositoryId: $repo
    refUpdates: [{name: $name, beforeOid: $before, afterOid: $after}]
  }) { clientMutationId }
}
"""


def gh(*args, **kwargs):
    done = subprocess.run(["gh", *args], capture_output=True, text=True, **kwargs)
    if done.returncode:
        raise RuntimeError(f"gh {' '.join(args[:2])}: {done.stderr.strip()[:500]}")
    return done.stdout.strip()


def needs_human(files):
    names = {name for f in files for name in (f["filename"], f.get("previous_filename")) if name}
    return sorted(n for n in names if not AUTO.search(n) or PROTECTED.search(n))


def file_list(files, limit):
    lines = []
    for name in files[:limit]:
        label = escape(" ".join(name.splitlines()), quote=False).replace("@", "@\u200b")
        lines.append(f"- `{label}`")
    if len(files) > limit:
        lines.append(f"- 그 외 {len(files) - limit}개")
    return "\n".join(lines)


def notice(api, pull, text):
    comments = f"{api}/issues/{pull['number']}/comments"
    found = gh("api", "--paginate", comments, "--jq",
               f'.[] | select(.user.login == "github-actions[bot]" and (.body | startswith("{MARKER}")))'
               ' | {id, body}')
    previous = [json.loads(line) for line in found.splitlines()]
    body = (f"{MARKER}\n{text}\n\n기준 커밋 `{pull['head']['sha'][:7]}`\n"
            "이후 새 커밋이 올라왔다면 AI 검증 댓글에서 최신 결과를 확인해 주세요.")
    if any(comment["body"] == body for comment in previous):
        return

    # 기존 댓글을 수정하면 알림이 가지 않는다.
    gh("api", comments, "--input", "-", "--silent", input=json.dumps({"body": body}))
    for comment in previous:
        try:
            gh("api", "-X", "DELETE", f"{api}/issues/comments/{comment['id']}", "--silent")
        except (RuntimeError, OSError) as error:
            print(f"이전 머지 안내 댓글 {comment['id']}을 지우지 못했습니다. {error}")


def eligible(pull, repo, sha):
    return (pull["state"] == "open" and not pull["draft"] and pull["base"]["ref"] == "main"
            and pull["head"]["sha"] == sha and (pull["head"]["repo"] or {}).get("full_name") == repo)


def main(repo, sha):
    """같은 커밋을 쓰는 PR이 여럿일 수 있으므로, AI 검증이 기록한 PR을 기준으로 나머지를 확인한다."""
    api = f"repos/{repo}"
    ai = next((s for s in json.loads(gh("api", f"{api}/commits/{sha}/status"))["statuses"]
               if s["context"] == "ai-review"), None)
    if not ai or ai["state"] != "success":
        return "대기: AI 검증이 통과하지 않음"
    match = re.fullmatch(rf"https://github\.com/{re.escape(repo)}/pull/(\d+)", ai["target_url"] or "")
    if not match:
        return "대상 없음"
    number = int(match[1])
    pull = json.loads(gh("api", f"{api}/pulls/{number}"))
    if not eligible(pull, repo, sha):
        return "대상 없음"
    runs = json.loads(gh("api", f"{api}/actions/workflows/pr.yml/runs?head_sha={sha}&event=pull_request"))
    ci = next((r["conclusion"] for r in runs["workflow_runs"]
               if number in [p["number"] for p in r["pull_requests"]]), None)
    if ci != "success":
        return f"대기: CI={ci}"

    files = [json.loads(line) for line in gh(
        "api", "--paginate", f"{api}/pulls/{number}/files", "--jq",
        ".[] | {filename, previous_filename}").splitlines()]
    # 조회하는 사이 대상 브랜치나 커밋이 바뀌었을 수 있다.
    pull = json.loads(gh("api", f"{api}/pulls/{number}"))
    if not eligible(pull, repo, sha):
        return "대상 없음"
    title = "## 🟡 머지할 차례입니다\n\n"
    # 파일 목록 API는 3,000개까지만 준다. 전부 확인하지 못하면 자동 머지하지 않는다.
    if len(files) != pull["changed_files"]:
        notice(api, pull, title + "변경된 파일을 모두 확인하지 못했습니다. 전체 변경 내용을 확인한 뒤 머지해 주세요.")
        return "사람 확인"
    if AI_HUMAN in (ai["description"] or ""):
        notice(api, pull, title + "AI 검증 댓글을 읽고 문제가 없으면 머지해 주세요.")
        return "사람 확인"
    reasons = needs_human(files)
    if reasons:
        notice(api, pull, title + "아래 파일의 변경 내용을 확인한 뒤 머지해 주세요.\n\n" + file_list(reasons, 50))
        return "사람 확인"

    try:
        gh("pr", "merge", str(number), "--repo", repo, "--rebase", "--match-head-commit", sha)
    except RuntimeError:
        notice(api, pull, "## 🟠 자동 머지하지 못했습니다\n\n"
                          "브랜치가 최신 main보다 뒤처졌거나 충돌이 있다면 개발 AI에게 브랜치를 갱신해 푸시하고 "
                          "AI 검증을 다시 실행해 달라고 요청해 주세요. 그 외에는 PR 머지 워크플로의 로그를 확인해 주세요.")
        raise

    branch = pull["head"]["ref"]
    if branch != "main":
        # 머지 후 새로 올라온 커밋을 지우지 않도록 확인과 삭제를 한 요청으로 처리한다.
        try:
            gh("api", "graphql", "-f", f"query={DELETE_BRANCH}", "-f", f"repo={pull['base']['repo']['node_id']}",
               "-f", f"name=refs/heads/{branch}", "-f", f"before={sha}", "-f", "after=" + "0" * 40)
        except (RuntimeError, OSError):
            print(f"브랜치를 삭제하지 못했습니다. {branch!r}")
    return "머지 완료"


if __name__ == "__main__":
    print(main(os.environ["GITHUB_REPOSITORY"], sys.argv[1]))

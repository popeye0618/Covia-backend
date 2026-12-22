"""CI와 AI 검증이 모두 통과한 PR을 머지하거나 사람에게 넘긴다. merge.yml이 main의 코드로 실행한다."""
import json
import os
import re
import subprocess
import sys

MARKER = "<!-- covia-merge -->"
# 여기에 맞는 파일만 자동 머지한다. 새로운 위치의 파일은 기본으로 사람이 확인한다.
AUTO = re.compile(r"^src/test/|^src/main/resources/templates/|^src/main/java/com/covia/api/(?!auth/|user/)[^/]+/")
# 허용된 위치 안에서도 이름으로 알 수 있는 인증·설정·마이그레이션은 사람이 확인한다.
# 이름에 드러나지 않는 변경은 AI 검증자가 코드를 읽고 판단해 ai-review 상태에 남긴다.
PROTECTED = re.compile(r"^src/main/.*(/login/|/config/|migration|Auth|Login|Guest|Password|Security|Config)")
AI_HUMAN = "사람 확인"


def gh(*args, **kwargs):
    done = subprocess.run(["gh", *args], capture_output=True, text=True, **kwargs)
    if done.returncode:
        raise RuntimeError(f"gh {' '.join(args[:2])}: {done.stderr.strip()[:500]}")
    return done.stdout.strip()


def needs_human(files):
    names = {name for f in files for name in (f["filename"], f.get("previous_filename")) if name}
    return sorted(n for n in names if not AUTO.search(n) or PROTECTED.search(n))


def notice(api, number, text):
    found = gh("api", "--paginate", f"{api}/issues/{number}/comments", "--jq",
               f'.[] | select(.user.login == "github-actions[bot]" and (.body | startswith("{MARKER}"))) | .id')
    target = (["-X", "PATCH", f"{api}/issues/comments/{found.splitlines()[-1]}"] if found
              else [f"{api}/issues/{number}/comments"])
    gh("api", *target, "--input", "-", "--silent", input=json.dumps({"body": f"{MARKER}\n{text}"}))


def main(repo, sha):
    api = f"repos/{repo}"
    ci = gh("api", f"{api}/actions/workflows/pr.yml/runs?head_sha={sha}&event=pull_request",
            "--jq", ".workflow_runs[0].conclusion")
    ai = next((s for s in json.loads(gh("api", f"{api}/commits/{sha}/status"))["statuses"]
               if s["context"] == "ai-review"), {"state": "없음"})
    if (ci, ai["state"]) != ("success", "success"):
        return f"대기: CI={ci} AI={ai['state']}"

    pulls = [p for p in json.loads(gh("api", f"{api}/commits/{sha}/pulls"))
             if p["state"] == "open" and not p["draft"] and p["base"]["ref"] == "main"
             and p["head"]["sha"] == sha and p["html_url"] == ai["target_url"]
             and (p["head"]["repo"] or {}).get("full_name") == repo]
    if not pulls:
        return "대상 없음"
    number = str(pulls[0]["number"])

    files = [json.loads(line) for line in gh(
        "api", "--paginate", f"{api}/pulls/{number}/files", "--jq",
        ".[] | {filename, previous_filename}").splitlines()]
    # 파일 목록 API는 3,000개까지만 준다. 전부 확인하지 못하면 자동 머지하지 않는다.
    if len(files) != int(gh("api", f"{api}/pulls/{number}", "--jq", ".changed_files")):
        notice(api, number, "검증은 통과했지만 변경 파일을 모두 확인하지 못했습니다. 사람이 확인하고 머지하세요.")
        return "사람 확인"
    if AI_HUMAN in (ai["description"] or ""):
        notice(api, number, "검증을 모두 통과했습니다. AI 검증 댓글의 이유를 사람이 확인하고 머지하세요.")
        return "사람 확인"
    reasons = needs_human(files)
    if reasons:
        shown = "\n".join(f"- `{name}`" for name in reasons[:50])
        rest = f"\n- 그 외 {len(reasons) - 50}개" if len(reasons) > 50 else ""
        notice(api, number, f"검증을 모두 통과했습니다. 아래 파일은 사람이 확인하고 머지해야 합니다.\n\n{shown}{rest}")
        return "사람 확인"

    try:
        gh("pr", "merge", number, "--repo", repo, "--rebase", "--delete-branch", "--match-head-commit", sha)
    except RuntimeError:
        notice(api, number, "검증은 통과했지만 자동 머지하지 못했습니다. 브랜치가 최신 main보다 뒤처졌거나 충돌이 "
                            "있으면 갱신해 푸시하고 AI 검증을 다시 실행하세요. 아니면 PR 머지 워크플로의 로그를 확인하세요.")
        raise
    return "머지 완료"


if __name__ == "__main__":
    print(main(os.environ["GITHUB_REPOSITORY"], sys.argv[1]))

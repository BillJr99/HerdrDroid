#!/usr/bin/env python3
"""builds-when-needed-1227 item 2: may this main push end early?

The caller (the `reuse` job in .github/workflows/build.yml) runs this on a push. It ends the run
early only when the pushed sha already has a trusted full run of the same workflow file:

  * the event is a push to refs/heads/main (a tag, a dispatch and a pull request never skip);
  * a completed, successful `build.yml` run exists for exactly this sha;
  * every job of that run is success or skipped, and the gate jobs the release needs
    (repo-checks, compile, lint, build, unit-tests-summary, ui-emulator) are present and success;
  * that run really carries the HerdrDroid-apk artifact, so bill-hd-publish can download it.

Anything else (no run, red run, failed lookup, missing job, missing artifact, a non-main event)
prints skip=false, so the full build runs. Run from the repository root:

    EVENT_NAME=push REF=refs/heads/main SHA=<sha> REPOSITORY=<owner/repo> \
        GITHUB_OUTPUT=/dev/stdout python3 -I tools/ci/reuse_check.py
"""
import json
import os
import subprocess
import sys

# The job names as `gh run view --json jobs` reports them (the workflow keys use hyphens).
GATE_JOBS = ("repo-checks", "compile", "lint", "build", "unit tests summary", "ui-emulator")
APK_ARTIFACT = "HerdrDroid-apk"


def gh(*args):
    return subprocess.run(["gh", *args], capture_output=True, text=True)


def emit(skip, run=""):
    line = "skip=%s\nreuse_run=%s\n" % ("true" if skip else "false", run)
    out = os.environ.get("GITHUB_OUTPUT")
    if out:
        with open(out, "a", encoding="utf-8") as f:
            f.write(line)
    else:
        sys.stdout.write(line)
    return 0


def trusted(run_id, repository):
    """Every job clean and the gate jobs present, plus the APK artifact really there."""
    listed = gh("run", "view", str(run_id), "-R", repository, "--json", "jobs")
    if listed.returncode != 0:
        return False
    try:
        jobs = json.loads(listed.stdout or "{}").get("jobs", [])
    except ValueError:
        return False
    names = set()
    for job in jobs:
        conclusion = job.get("conclusion")
        if conclusion not in ("success", "skipped"):
            return False
        names.add(job.get("name"))
    if any(job not in names for job in GATE_JOBS):
        return False
    artifacts = gh("api", "repos/%s/actions/runs/%s/artifacts" % (repository, run_id))
    if artifacts.returncode != 0:
        return False
    try:
        names = [a.get("name") for a in json.loads(artifacts.stdout or "{}").get("artifacts", [])]
    except ValueError:
        return False
    return APK_ARTIFACT in names


def main():
    if os.environ.get("EVENT_NAME") != "push" or os.environ.get("REF") != "refs/heads/main":
        return emit(False)
    sha = os.environ.get("SHA", "")
    repository = os.environ.get("REPOSITORY", "")
    if not sha or not repository:
        return emit(False)
    listed = gh("run", "list", "--workflow", "build.yml", "--commit", sha,
                "--json", "databaseId,status,conclusion,headSha", "-R", repository)
    if listed.returncode != 0:
        return emit(False)   # a failed lookup must never hide the build
    try:
        runs = json.loads(listed.stdout or "[]")
    except ValueError:
        return emit(False)
    candidates = [r for r in runs if isinstance(r, dict) and r.get("headSha") == sha
                  and r.get("status") == "completed" and r.get("conclusion") == "success"]
    candidates.sort(key=lambda r: int(r.get("databaseId") or 0), reverse=True)
    for run in candidates:
        run_id = run.get("databaseId")
        if run_id and trusted(run_id, repository):
            return emit(True, str(run_id))
    return emit(False)


if __name__ == "__main__":
    sys.exit(main())

"""Publish the two Android assets only after GitHub verifies both digests."""
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys


CHECKSUMS = "SHA256SUMS"


def gh(*args: str) -> str:
    return subprocess.check_output(["gh", *args], text=True).strip()


def check_tag(repo: str, tag: str, commit: str) -> None:
    # The commits endpoint resolves both annotated and lightweight tags.
    remote = gh("api", f"repos/{repo}/commits/refs/tags/{tag}", "--jq", ".sha")
    if remote != commit:
        raise SystemExit(f"{tag} is no longer at the checked commit {commit}")


def find_release(repo: str, tag: str) -> dict | None:
    # Listing as a writer includes drafts, unlike the published release endpoint.
    pages = json.loads(gh("api", f"repos/{repo}/releases?per_page=100", "--paginate", "--slurp"))
    matches = [item for page in pages for item in page if item["tag_name"] == tag]
    if len(matches) > 1:
        raise SystemExit(f"Multiple releases for {tag}, refusing to pick one")
    return matches[0] if matches else None


def missing_assets(release: dict, expected: dict[str, str]) -> list[str]:
    remaining = expected.copy()
    for asset in release["assets"]:
        name = asset["name"]
        if asset["state"] != "uploaded" or name not in remaining or asset.get("digest") != remaining[name]:
            raise SystemExit(f"Unexpected or mismatched release asset: {name}")
        del remaining[name]
    return list(remaining)


def publish(directory: Path, repo: str, tag: str, commit: str) -> None:
    if not re.fullmatch(r"v[0-9]+\.[0-9]+\.[0-9]+", tag):
        raise SystemExit("Expected a vX.Y.Z tag")
    version = tag[1:]
    apk = f"APM-{version}.apk"
    with (directory / apk).open("rb") as file:
        digest = hashlib.file_digest(file, "sha256").hexdigest()
    sums = (directory / CHECKSUMS).read_bytes()
    if sums != f"{digest}  {apk}\n".encode():
        raise SystemExit("SHA256SUMS does not match the signed APK")
    expected = {apk: f"sha256:{digest}", CHECKSUMS: f"sha256:{hashlib.sha256(sums).hexdigest()}"}

    check_tag(repo, tag, commit)
    marker = f"<!-- apm-release:{commit} -->"
    release = find_release(repo, tag)
    if release is None:
        notes = (
            f"{marker}\nAndroid `com.jinof.apm` · {tag}\n\n"
            f"下载 `{apk}` 和 `{CHECKSUMS}`，在同一目录执行 `shasum -a 256 -c {CHECKSUMS}` 校验安装包。"
        )
        gh("release", "create", tag, "--repo", repo, "--verify-tag", "--draft",
           "--target", commit, "--title", f"APM {version}", "--notes", notes, "--generate-notes")
        release = find_release(repo, tag)
    if not release or marker not in (release["body"] or ""):
        raise SystemExit(f"Cannot identify a workflow-owned release for {tag} at {commit}")

    missing = missing_assets(release, expected)
    if not release["draft"]:
        if missing:
            raise SystemExit(f"Published release {tag} is missing assets")
        print(f"{tag} is already published with matching assets")
        return

    if missing:
        gh("release", "upload", tag, "--repo", repo, *(str(directory / name) for name in missing))
    endpoint = f"repos/{repo}/releases/{release['id']}"
    current = json.loads(gh("api", endpoint))
    if current["tag_name"] != tag or not current["draft"] or marker not in (current["body"] or ""):
        raise SystemExit("The release draft changed during upload")
    if missing_assets(current, expected):
        raise SystemExit("Release upload is incomplete")
    check_tag(repo, tag, commit)
    print(gh("api", endpoint, "--method", "PATCH", "-F", "draft=false", "--jq", ".html_url"))


if __name__ == "__main__":
    publish(Path(sys.argv[1]), os.environ["GITHUB_REPOSITORY"], os.environ["GITHUB_REF_NAME"],
            os.environ["RELEASE_COMMIT"])

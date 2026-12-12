"""Exercise the GitHub release state transitions without writing to GitHub."""
import hashlib
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

from scripts import publish_android as release


class AndroidReleaseTest(unittest.TestCase):
    def setUp(self):
        tmp = TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.directory = Path(tmp.name)
        self.tag = "v1.2.3"
        self.commit = "a" * 40
        apk = b"test input"
        (self.directory / release.APK).write_bytes(apk)
        (self.directory / release.CHECKSUMS).write_text(
            f"{hashlib.sha256(apk).hexdigest()}  {release.APK}\n"
        )
        self.draft = {
            "id": 17, "tag_name": self.tag, "draft": True,
            "body": f"<!-- apm-release:{self.commit} -->", "assets": [],
        }

    def asset(self, name):
        digest = hashlib.sha256((self.directory / name).read_bytes()).hexdigest()
        return {"name": name, "state": "uploaded", "digest": "sha256:" + digest}

    def publish(self):
        release.publish(self.directory, "owner/repo", self.tag, self.commit)

    @patch.object(release, "gh")
    def test_new_release_stays_draft_until_both_uploads_and_tag_are_verified(self, gh):
        complete = dict(self.draft, assets=[self.asset(release.APK), self.asset(release.CHECKSUMS)])
        gh.side_effect = [
            self.commit, "[[]]", "", json.dumps([[], [self.draft]]),
            "", json.dumps(complete), self.commit, "published",
        ]
        self.publish()
        create = gh.call_args_list[2].args
        self.assertEqual(create[:3], ("release", "create", self.tag))
        self.assertIn("--verify-tag", create)
        self.assertIn("--draft", create)
        self.assertIn(self.draft["body"], create[create.index("--notes") + 1])
        self.assertEqual(gh.call_args_list[4].args[:3], ("release", "upload", self.tag))
        self.assertIn("draft=false", gh.call_args.args)

    @patch.object(release, "gh")
    def test_retry_uploads_only_the_missing_file_and_refuses_a_moved_tag(self, gh):
        self.draft["assets"].append(self.asset(release.APK))
        complete = dict(self.draft, assets=[self.asset(release.APK), self.asset(release.CHECKSUMS)])
        gh.side_effect = [self.commit, json.dumps([[self.draft]]), "", json.dumps(complete), "b" * 40]
        with self.assertRaisesRegex(SystemExit, "no longer"):
            self.publish()
        self.assertEqual(gh.call_args_list[2].args, (
            "release", "upload", self.tag, "--repo", "owner/repo", str(self.directory / release.CHECKSUMS),
        ))
        self.assertEqual(gh.call_count, 5)

    @patch.object(release, "gh")
    def test_published_release_is_read_only(self, gh):
        self.draft.update(draft=False, assets=[self.asset(release.APK), self.asset(release.CHECKSUMS)])
        gh.side_effect = [self.commit, json.dumps([[self.draft]])]
        self.publish()
        self.assertEqual(gh.call_count, 2)

    @patch.object(release, "gh")
    def test_unrelated_draft_and_conflicting_upload_are_preserved(self, gh):
        for item in (dict(self.draft, body="manual notes"),
                     dict(self.draft, assets=[dict(self.asset(release.APK), digest="wrong")])):
            with self.subTest(item=item):
                gh.reset_mock()
                gh.side_effect = [self.commit, json.dumps([[item]])]
                with self.assertRaises(SystemExit):
                    self.publish()
                self.assertEqual(gh.call_count, 2)

    @patch.object(release, "gh")
    def test_failed_upload_never_publishes_the_draft(self, gh):
        incomplete = dict(self.draft, assets=[self.asset(release.APK)])
        gh.side_effect = [self.commit, json.dumps([[self.draft]]), "", json.dumps(incomplete)]
        with self.assertRaisesRegex(SystemExit, "incomplete"):
            self.publish()
        self.assertEqual(gh.call_count, 4)

    @patch.object(release, "gh")
    def test_invalid_tag_or_checksum_fails_before_contacting_github(self, gh):
        with self.assertRaisesRegex(SystemExit, "vX.Y.Z"):
            release.publish(self.directory, "owner/repo", "main", self.commit)
        (self.directory / release.CHECKSUMS).write_text("invalid")
        with self.assertRaisesRegex(SystemExit, "SHA256SUMS"):
            self.publish()
        gh.assert_not_called()

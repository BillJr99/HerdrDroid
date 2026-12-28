"""Unit tests for tools/release-patches.py: the frame header read and the metadata shape.

The header bytes are a real `zstd --patch-from` frame header (zstd 1.5.7): magic, a frame header
descriptor with Single_Segment_flag and a 2-byte Frame_Content_Size, then the window-less body.
"""

import importlib.util
import unittest
from pathlib import Path
from unittest import mock

SPEC = importlib.util.spec_from_file_location(
    "release_patches", Path(__file__).resolve().parent / "release-patches.py")
rp = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(rp)

VERIFY_SPEC = importlib.util.spec_from_file_location(
    "verify_release_patches", Path(__file__).resolve().parent / "verify-release-patches.py")
vr = importlib.util.module_from_spec(VERIFY_SPEC)
VERIFY_SPEC.loader.exec_module(vr)


class FrameHeaderTest(unittest.TestCase):
    def test_a_single_segment_header_reports_the_content_size_and_window(self):
        # zstd 1.5.7 --patch-from, 52000-byte target. The 2-byte field stores size - 256.
        data = bytes.fromhex("28b52ffd6420ca01590650ed")
        window, content = rp.frame_header(data)
        self.assertEqual(52000, window)
        self.assertEqual(52000, content)

    def test_a_two_byte_content_size_is_read_as_value_plus_256(self):
        # The same descriptor with the field 0x0001 is 257 bytes.
        data = bytes.fromhex("28b52ffd640100") + b"\x00" * 8
        window, content = rp.frame_header(data)
        self.assertEqual(257, content)

    def test_a_window_descriptor_is_read_when_single_segment_is_clear(self):
        # Single_Segment_flag clear, window descriptor 0x00 -> 1 KiB window, no content size.
        data = bytes.fromhex("28b52ffd0000") + b"\x00" * 8
        window, content = rp.frame_header(data)
        self.assertEqual(1024, window)
        self.assertEqual(0, content)

    def test_a_non_zstd_prefix_is_rejected(self):
        with self.assertRaises(ValueError):
            rp.frame_header(b"NOTAZSTDFRAME" * 4)

    def test_a_truncated_header_is_rejected(self):
        with self.assertRaises(ValueError):
            rp.frame_header(b"\x28\xb5\x2f\xfd")


def patch(from_version, **over):
    p = {
        "from": from_version, "to": "2.3.10",
        "name": f"HerdrDroid-{from_version}-to-2.3.10.zst",
        "url": f"https://github.com/BillJr99/HerdrDroid/releases/download/v2.3.10/HerdrDroid-{from_version}-to-2.3.10.zst",
        "size": 10, "sha256": "b" * 64,
        "sourceSize": 999, "sourceSha256": "c" * 64,
        "targetSize": 1000, "targetSha256": "a" * 64, "window": 4096,
    }
    p.update(over)
    return p


def metadata(patches=None):
    return {
        "version": "2.3.10",
        "apk": {"name": "HerdrDroid-2.3.10.apk", "size": 1000, "sha256": "a" * 64},
        "patches": [patch("2.3.8"), patch("2.3.9")] if patches is None else patches,
    }


class MetadataValidationTest(unittest.TestCase):
    def test_a_complete_unique_set_is_accepted(self):
        self.assertEqual(2, len(rp.validate_metadata(metadata(), expect_patches=2)))

    def test_an_empty_or_missing_patch_list_is_rejected(self):
        with self.assertRaises(ValueError):
            rp.validate_metadata(metadata([]))
        missing = metadata()
        del missing["patches"]
        with self.assertRaises(ValueError):
            rp.validate_metadata(missing)

    def test_a_duplicate_source_or_name_is_rejected(self):
        with self.assertRaises(ValueError):
            rp.validate_metadata(metadata([patch("2.3.9"), patch("2.3.9")]))
        with self.assertRaises(ValueError):
            rp.validate_metadata(metadata([patch("2.3.8"), patch("2.3.9", name="HerdrDroid-2.3.8-to-2.3.10.zst")]))

    def test_a_missing_field_or_bad_hash_is_rejected(self):
        broken = patch("2.3.9")
        del broken["sourceSha256"]
        with self.assertRaises(ValueError):
            rp.validate_metadata(metadata([patch("2.3.8"), broken]))
        with self.assertRaises(ValueError):
            rp.validate_metadata(metadata([patch("2.3.8"), patch("2.3.9", sha256="xyz")]))

    def test_a_patch_that_does_not_target_the_release_is_rejected(self):
        with self.assertRaises(ValueError):
            rp.validate_metadata(metadata([patch("2.3.8"), patch("2.3.9", targetSha256="d" * 64)]))
        with self.assertRaises(ValueError):
            rp.validate_metadata(metadata([patch("2.3.8"), patch("2.3.9", to="2.3.9")]))

    def test_the_expected_patch_count_is_enforced(self):
        with self.assertRaises(ValueError):
            rp.validate_metadata(metadata(), expect_patches=3)


class VerifyScriptTest(unittest.TestCase):
    def test_asset_names_must_be_plain_file_names(self):
        self.assertEqual("HerdrDroid-2.3.9-to-2.3.10.zst",
                         vr.asset_name("HerdrDroid-2.3.9-to-2.3.10.zst"))
        for bad in ("../../databases/x", "/data/local/tmp/x", "..\\x", "a/b", ".", "..", "", None):
            self.assertIsNone(vr.asset_name(bad))

    def test_a_download_error_is_a_fail_line_not_a_traceback(self):
        with mock.patch.object(vr.urllib.request, "urlopen", side_effect=OSError("no route")):
            with self.assertRaises(SystemExit) as raised:
                vr.download("https://example.invalid/x.zst", Path("/tmp/never-written"), 10)
        self.assertIn("FAIL", str(raised.exception))

    def test_an_over_long_download_is_refused(self):
        class BigResponse:
            def __enter__(self):
                return self

            def __exit__(self, *args):
                return False

            def read(self, n):
                return b"x" * (n + 1)

        with mock.patch.object(vr.urllib.request, "urlopen", return_value=BigResponse()):
            with self.assertRaises(SystemExit) as raised:
                vr.download("https://example.invalid/x.zst", Path("/tmp/never-written"), 10)
        self.assertIn("FAIL", str(raised.exception))


class ReleaseWorkflowTest(unittest.TestCase):
    ROOT = Path(__file__).resolve().parents[1]

    def setUp(self):
        self.workflow = (self.ROOT / ".github/workflows/release-apk.yml").read_text()

    def test_an_existing_release_is_left_completely_alone(self):
        self.assertNotIn("--clobber", self.workflow)
        self.assertNotIn("gh release upload", self.workflow)
        self.assertIn("already has a release; leaving it unchanged", self.workflow)

    def test_patches_are_built_verified_and_attached_when_the_release_is_created(self):
        self.assertIn("release-patches.py", self.workflow)
        self.assertIn("--expect 2", self.workflow)
        self.assertIn('assets=("$f" out/HerdrDroid.apk "${patch_assets[@]}")', self.workflow)


if __name__ == "__main__":
    unittest.main()

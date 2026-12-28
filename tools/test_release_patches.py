"""Unit tests for tools/release-patches.py: the frame header read and the metadata shape.

The header bytes are a real `zstd --patch-from` frame header (zstd 1.5.7): magic, a frame header
descriptor with Single_Segment_flag and a 2-byte Frame_Content_Size, then the window-less body.
"""

import importlib.util
import unittest
from pathlib import Path

SPEC = importlib.util.spec_from_file_location(
    "release_patches", Path(__file__).resolve().parent / "release-patches.py")
rp = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(rp)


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


if __name__ == "__main__":
    unittest.main()

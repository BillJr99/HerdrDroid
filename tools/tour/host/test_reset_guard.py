"""Pure tests for the container-only tour reset guard."""

import unittest

from reset_guard import reset_eligible


class ResetGuardTest(unittest.TestCase):
    def test_wrong_user_fails(self):
        self.assertFalse(reset_eligible("bill", "/home/harbor", True))

    def test_wrong_home_fails(self):
        self.assertFalse(reset_eligible("harbor", "/home/meadow", True))

    def test_missing_marker_fails(self):
        self.assertFalse(reset_eligible("harbor", "/home/harbor", False))

    def test_valid_fixture_users_pass(self):
        for user in ("harbor", "meadow"):
            self.assertTrue(reset_eligible(user, f"/home/{user}", True))


if __name__ == "__main__":
    unittest.main()

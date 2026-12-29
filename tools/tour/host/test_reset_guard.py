"""Pure tests for the container-only tour reset guard."""

import unittest

from reset_guard import EXPECTED_HOME_PREFIX, reset_eligible


class ResetGuardTest(unittest.TestCase):
    def test_wrong_user_fails(self):
        self.assertFalse(reset_eligible("visitor", EXPECTED_HOME_PREFIX + "harbor", True))

    def test_wrong_home_fails(self):
        self.assertFalse(reset_eligible("harbor", EXPECTED_HOME_PREFIX + "meadow", True))

    def test_missing_marker_fails(self):
        self.assertFalse(reset_eligible("harbor", EXPECTED_HOME_PREFIX + "harbor", False))

    def test_valid_fixture_users_pass(self):
        for user in ("harbor", "meadow"):
            self.assertTrue(reset_eligible(user, f"/home/{user}", True))


if __name__ == "__main__":
    unittest.main()

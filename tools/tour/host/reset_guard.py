"""Pure safety guard for the destructive synthetic tour reset."""

EXPECTED_USERS = frozenset(("harbor", "meadow"))
EXPECTED_HOME_PREFIX = "/home/"
IMAGE_MARKER = "/etc/herdr-tour-image"


def reset_eligible(user, home, marker_exists):
    """Return true only for a dedicated tour-image user and matching home."""
    return (
        user in EXPECTED_USERS
        and isinstance(home, str)
        and home == f"{EXPECTED_HOME_PREFIX}{user}"
        and marker_exists is True
    )

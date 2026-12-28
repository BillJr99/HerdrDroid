"""Files whose names say that they hold a secret: the Changes screen lists them and never reads them."""
import os
import sys
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from test_changes import Folder  # noqa: E402


class Secrets(Folder):
    NAMES = ("app/prod.env", "deploy.pem", "x.key", "credentials.json", "config/secrets.yaml", "credentials", "service-account.json",
             "my-api-key.txt", "release.jks")

    def test_named_files_are_listed_and_not_read(self):
        for n in self.NAMES:
            self.write(n, "marker-value\n")
        self.git("add", "-A")
        self.write("later.env", "marker-value\n")
        r = self.list()
        self.assertEqual(set(self.NAMES) | {"later.env"}, {f["path"] for f in r["files"] if f.get("secret")})
        self.assertNotIn("add", self.one("untracked", "later.env", r))
        for f in r["files"]:
            d = self.diff(f)
            self.assertEqual((True, []), (d["secret"], d["lines"]))

    def test_a_secret_file_under_a_new_name(self):
        self.write("app.env", "".join("K%d=marker\n" % i for i in range(9)))
        self.commit()
        self.git("mv", "app.env", "plain.txt")
        f = self.one("staged", "plain.txt")
        self.assertTrue(f["secret"])
        self.assertTrue(self.diff(f)["secret"])

    def test_ordinary_names_are_shown(self):
        for n in ("env.example", "Secrets.kt", "tokenizer.py", "keyboard.txt", "author.json", "secrets.example.yaml"):
            self.write(n, "ok\n")
        self.assertEqual([], [f["path"] for f in self.list()["files"] if f.get("secret")])


if __name__ == "__main__":
    unittest.main()

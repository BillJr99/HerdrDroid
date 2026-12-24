"""Files that look like secrets and app/src/main/assets/checkpoint.py: never kept, never changed. All contents are made up."""
import os
import sys
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from test_checkpoint import REFS, Repository


class Secrets(Repository):
    NAMES = [".env", ".env.local", "x/prod.env", "id_ed25519", "server.pem", "k.key", ".npmrc", "credentials.json", "db-password.txt",
             "client.secret", "api_key", "secrets/anything.py", ".aws/config", "release.jks", "private_key.pem", "auth.json"]
    # By its first line, whatever its name is.
    BODY = "notes.txt"
    FINE = [".env.example", "tokenizer.py", "SecretDrop.kt", "id_rsa.pub", "keyboard.txt", "a.txt"]

    def test_not_kept_and_not_touched(self):
        names = self.NAMES + [self.BODY]
        for n in self.NAMES:
            self.write(n, "hidden-%s\n" % n)
        self.write(self.BODY, "-----BEGIN OPENSSH " + "PRIVATE KEY-----\nhidden-body\n")
        for n in self.FINE:
            self.write(n, "fine\n")
        # Tracked by git makes no difference.
        self.commit()
        name = self.make()
        self.assertEqual(sorted(self.FINE), sorted(self.kept(name)))
        self.assertEqual({n: "looks like a secret" for n in names}, self.left(self.look(name)))
        for n in names:
            self.write(n, "changed\n")
        os.unlink(self.path("k.key"))
        self.write("new.env", "made later\n")
        self.write("a.txt", "changed\n")
        self.undo(self.undo(name)["before"])
        self.undo(name)
        for n in names:
            if n != "k.key":
                self.assertEqual("changed\n", self.read(n), n)
        self.assertFalse(self.there("k.key"))
        self.assertEqual("made later\n", self.read("new.env"))
        self.assertEqual("fine\n", self.read("a.txt"))
        for line in self.git("rev-list", "--objects", "--glob=" + REFS + "*").splitlines():
            sha = line.split(" ")[0]
            if self.git("cat-file", "-t", sha).strip() == "blob":
                text = self.git("cat-file", "blob", sha)
                self.assertNotIn("hidden-", text)
                self.assertNotIn("made later", text)


if __name__ == "__main__":
    unittest.main()

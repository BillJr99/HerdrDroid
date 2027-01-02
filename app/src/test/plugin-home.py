# Some shipped tools use the account home even when HOME is set. Run their
# original files in child interpreters with both pointing at the test directory.
import os, subprocess, sys
original = subprocess.run
sandbox = """
import os, pwd, runpy, sys, types
pwd.getpwuid = lambda uid: types.SimpleNamespace(pw_dir=os.environ["HOME"])
sys.argv.pop(0)
sys.path.insert(0, os.path.dirname(os.path.realpath(sys.argv[0])))
runpy.run_path(sys.argv[0], run_name="__main__")
"""
def isolated(args, **kwargs):
    if args[0] == "python3" and args[1:3] == ["-I", "-B"]:
        args = [sys.executable, "-I", "-B", "-c", sandbox] + args[3:]
    elif os.path.basename(args[0]) in ("user-ask-queue", "user-totp", "user-question"):
        assert os.path.realpath(args[0]).startswith(os.environ["HOME"] + "/")
        args = [sys.executable, "-I", "-B", "-c", sandbox] + args
    return original(args, **kwargs)
subprocess.run = isolated

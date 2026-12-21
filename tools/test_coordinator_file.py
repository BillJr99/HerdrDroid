import fcntl
import json
import pathlib
import subprocess
import tempfile
import unittest

SOURCE = pathlib.Path(__file__).resolve().parents[1] / 'app/src/main/java/com/billmongan/herdrdroid/cogload/CoordinatorFile.kt'


class CoordinatorFileTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.folder = pathlib.Path(folder.name)
        self.file = self.folder / '.herdrdroid/coordinator.json'

    def start(self, **changes):
        script = SOURCE.read_text().split('val coordinatorScript = """')[1].split('"""')[0]
        p = subprocess.Popen(['python3', '-c', script], env={'HOME': str(self.folder)},
                             stdin=subprocess.PIPE, stdout=subprocess.PIPE)
        p.stdin.write(json.dumps(changes).encode())
        p.stdin.close()
        return p

    def result(self, p):
        with p:
            return json.loads(p.stdout.read())

    def test_create_select_read_and_merge_after_lock(self):
        self.assertEqual(dict(version=1, settings={}), self.result(self.start()))
        self.assertEqual(0o600, self.file.stat().st_mode & 0o777)
        names = ['agent-' + c for c in 'abcde']
        self.assertEqual(names, self.result(self.start(order=names))['settings']['order'])
        with self.file.with_suffix('.json.lock').open('a') as lock:
            fcntl.flock(lock, fcntl.LOCK_EX)
            p = self.start(selected='agent-b', pane_id='p2')
            with self.assertRaises(subprocess.TimeoutExpired):
                p.wait(.2)
            self.file.write_text(json.dumps(dict(version=1, coordinator='agent-a',
                                                 extra=9, settings=dict(order=names, x=3))))
        saved = self.result(p)
        self.assertEqual(saved, self.result(self.start()))
        self.assertEqual(('agent-a','agent-b','p2',9), tuple(saved[k] for k in ('previous','coordinator','pane_id','extra')))
        self.assertEqual(dict(order=names, x=3, selected='agent-b'), saved['settings'])
        self.assertEqual(names[::-1], self.result(self.start(order=names[::-1]))['settings']['order'])
        self.assertIsNone(self.result(self.start(selected=None))['settings']['selected'])

    def test_initialize_once_and_recreate_after_removal(self):
        first = dict(selected='field-7', pane_id='p7')
        saved = self.result(self.start(initial=first))
        self.assertEqual('field-7', saved['coordinator'])
        self.assertEqual('p7', saved['pane_id'])
        self.assertEqual(saved, self.result(self.start(initial=dict(selected='other'))))
        self.file.rename(self.file.with_suffix('.old'))
        self.assertEqual(dict(version=1, settings={}), self.result(self.start()))

    def test_migration_preserves_pause_and_current_assignment(self):
        self.file.parent.mkdir()
        self.file.write_text(json.dumps(dict(version=1, paused=True, coordinator="agent-b")))
        saved = self.result(self.start(selected="agent-a", migrate=True))
        self.assertEqual("agent-a", saved["settings"]["selected"])
        self.assertTrue(saved["paused"])
        self.assertEqual("agent-b", saved["coordinator"])

    def test_reject_bad_input_without_replacing_file(self):
        self.file.parent.mkdir()
        for raw in ['{', '{"version":2}', '{"version":1,"settings":false}']:
            self.file.write_text(raw)
            self.assertIsNone(self.result(self.start(order=['agent-a'])))
            self.assertEqual(raw, self.file.read_text())
        self.file.write_text('{"version":1}')
        for patch in [dict(order=[]), dict(selected='a;exit'), dict(handoff_percent=100)]:
            self.assertIsNone(self.result(self.start(**patch)))
            self.assertEqual('{"version":1}', self.file.read_text())

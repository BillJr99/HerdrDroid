"""Synthetic Claude JSONL records: user prose is not an AskUserQuestion call."""
import json
import os
import re
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from test_kiro_reader import load


class ClaudeQuestions(unittest.TestCase):
    def read(self, records):
        with tempfile.TemporaryDirectory() as home:
            cwd = '/work/sample'
            folder = Path(home, '.claude', 'projects', re.sub(r'[^A-Za-z0-9]', '-', cwd))
            folder.mkdir(parents=True)
            (folder / 'demo.jsonl').write_text(''.join(json.dumps(r) + '\n' for r in records))
            return load(home).claude(cwd, {})['items']

    def test_pending_ask_only_reads_the_live_tail_and_skips_later_tool_output(self):
        with tempfile.TemporaryDirectory() as home:
            reader = load(home)
            path = Path(home, 'live.jsonl')
            args = {'questions': [{'question': '• line of text ' * 320, 'options': [{'label': 'A'}, {'label': 'B'}]}]}
            def ask(key):
                return {'type': 'assistant', 'message': {'content': [
                    {'type': 'tool_use', 'id': key, 'name': 'AskUserQuestion', 'input': args}]}}
            def result(key, size=1):
                return self.user([{'type': 'tool_result', 'tool_use_id': key, 'content': 'x' * size}])
            def append(*rows):
                with path.open('a') as stream:
                    for row in rows:
                        stream.write(json.dumps(row) + '\n')
            def read():
                return reader.claude('/work', {'askOnly': True})['items']
            reader.LIVE['ref'] = str(path)
            with path.open('wb') as stream:
                stream.seek(175_000_000)
                stream.write(b'\n')
            append(ask('old'), result('old'))
            self.assertEqual([], read())
            append(ask('new'))
            self.assertEqual(args, json.loads(read()[0]['input']))
            append(*(result(str(i), 110000) for i in range(20)), dict(ask('side'), isSidechain=True))
            self.assertEqual(['new'], [item['id'] for item in read()])
            append(result('new'))
            self.assertEqual([], read())

    def user(self, text):
        return {'type': 'user', 'message': {'role': 'user', 'content': text}}

    def test_user_numbered_text_is_only_a_user_item(self):
        items = self.read([self.user('1. Review first\n2. Save later')])
        self.assertEqual([i['t'] for i in items], ['user'])

    def test_a_shell_command_moved_to_the_background_says_so(self):
        # 2.2.33: Claude Code's own words, which may follow what the command printed first.
        moved = 'Command did not complete within its 120s timeout and was moved to the background (ID: b1a2c3). Output is being written to: /tmp/x'
        by_hand = 'Command was manually backgrounded by user with ID: b9. Output is being written to: /tmp/x.'
        out = lambda text: self.user('<bash-stdout>%s</bash-stdout><bash-stderr></bash-stderr>' % text)
        items = self.read([self.user('<bash-input>make all</bash-input>'), out('step one\nstep two\n' + moved),
                           self.user('<bash-input>make b</bash-input>'), out(by_hand),
                           self.user('<bash-input>make c</bash-input>'), out('done'),
                           self.user('<bash-input>make d</bash-input>'), out('it says: ' + moved)])
        self.assertEqual([i['text'] for i in items][:6], [
            '! make all', 'Moved to the background (ID b1a2c3) and still running. First output: step one',
            '! make b', 'Moved to the background (ID b9) and still running.', '! make c', 'done'])
        self.assertTrue(items[7]['text'].startswith('it says: '))

    def test_the_code_in_an_approval_queues_answer_is_masked(self):
        # 2.2.33: a one-time code never reaches the phone's copy of the chat.
        items = self.read([self.user('<bash-input>demo-ask-queue answer 123456 yes 3</bash-input>'),
                           self.user('<bash-input>demo-ask-queue answer 123 456 yes 3</bash-input>')])
        self.assertEqual([i['text'] for i in items], ['! demo-ask-queue answer *** yes 3'] * 2)

    MOVED = ('<bash-stdout>Command did not complete within its 120s timeout and was moved to the background (ID: %s). '
             'Output is being written to: /tmp/x</bash-stdout><bash-stderr></bash-stderr>')

    def ended(self, task, status='completed', how='completed (exit code 0)'):
        return ('<task-notification>\n<task-id>%s</task-id>\n<output-file>/tmp/x</output-file>\n<status>%s</status>\n'
                '<summary>Background command "make all" %s</summary>\n</task-notification>' % (task, status, how))

    def test_a_shell_command_that_ends_in_the_background_says_how(self):
        # 2.2.33: one line per command, whichever way Claude Code logs the end; the queue's own copy adds none.
        ways = [('b1', 'completed', 'completed (exit code 0)'), ('b2', 'failed', 'failed with exit code 143'),
                ('b3', 'killed', 'was stopped'), ('b4', 'failed', 'failed')]
        records = [self.user(self.MOVED % w[0]) for w in ways]
        for n, w in enumerate(ways):
            records.append({'type': 'queue-operation', 'operation': 'enqueue', 'content': self.ended(*w)})
            records.append(self.user(self.ended(*w)) if n % 2 else {'type': 'attachment', 'attachment': {
                'type': 'queued_command', 'commandMode': 'task-notification', 'prompt': self.ended(*w)}})
        records += [self.user(self.ended('b1')), self.user(self.ended('other-task')),
                    self.user('What does <task-notification><task-id>b1</task-id></task-notification> mean?')]
        self.assertEqual([i['text'] for i in self.read(records)][4:], [
            'Background command (ID b1) finished.', 'Background command (ID b2) failed with exit code 143.',
            'Background command (ID b3) was stopped.', 'Background command (ID b4) failed.', records[-1]['message']['content']])

    def test_a_move_and_its_end_are_read_from_text_blocks_too(self):
        block = lambda text: {'type': 'user', 'message': {'role': 'user', 'content': [{'type': 'text', 'text': text}]}}
        queued = lambda text: {'type': 'attachment', 'attachment': {'type': 'queued_command', 'prompt': [{'type': 'text', 'text': text}]}}
        for move, end in ((block, block), (block, self.user), (self.user, block), (self.user, queued)):
            items = self.read([move(self.MOVED % 'b1'), end(self.ended('b1'))])
            self.assertEqual([i['text'] for i in items], [
                'Moved to the background (ID b1) and still running.', 'Background command (ID b1) finished.'])

    def test_the_end_is_told_when_the_move_was_read_long_before(self):
        # The app reads only what is new; an app restart starts again from the end of the log.
        with tempfile.TemporaryDirectory() as home:
            folder = Path(home, '.claude', 'projects', '-work-sample')
            folder.mkdir(parents=True)
            log = folder / 'demo.jsonl'
            line = lambda text: json.dumps(self.user(text)) + '\n'
            log.write_text(line(self.MOVED % 'b1') + line(self.MOVED % 'b2'))
            claude = load(home).claude
            cur = json.loads(json.dumps(claude('/work/sample', {})['cur']))
            cur = claude('/work/sample', cur)['cur']  # nothing new
            with log.open('a') as f:
                f.write(line(self.ended('b2')))
            got = claude('/work/sample', cur)
            self.assertEqual([i['text'] for i in got['items']], ['Background command (ID b2) finished.'])
            with log.open('a') as f:
                f.write(line(self.ended('b2')) + line(self.ended('b1')))
            got = claude('/work/sample', got['cur'])
            self.assertEqual([i['text'] for i in got['items']], ['Background command (ID b1) finished.'])
            self.assertNotIn('bg', got['cur'])
            fresh = claude('/work/sample', {})['items']
            self.assertEqual([i['text'] for i in fresh if 'finished' in i['text']],
                             ['Background command (ID b2) finished.', 'Background command (ID b1) finished.'])
            self.assertEqual(claude('/work/sample', dict(got['cur'], bg='odd'))['items'], [])

    def test_options_and_results_stay_with_their_tool_ids(self):
        question = {'questions': [{'header': 'Color', 'question': 'Which color?',
                    'options': [{'label': 'Blue', 'description': 'A cool color.'},
                                {'label': 'Orange', 'description': 'A warm color.'}]}]}
        items = self.read([
            self.user('1. Review first\n2. Save later'),
            {'type': 'assistant', 'message': {'role': 'assistant', 'content': [
                {'type': 'tool_use', 'id': 'ask-a', 'name': 'AskUserQuestion', 'input': question}]}},
            self.user('1. Keep the draft\n2. Keep the sample'),
            {'type': 'user', 'message': {'role': 'user', 'content': [
                {'type': 'tool_result', 'tool_use_id': 'ask-a',
                 'content': 'User has answered your questions: "Which color?"="Blue".'}]}},
        ])
        self.assertEqual([i['t'] for i in items], ['user', 'tool', 'user', 'result'])
        self.assertEqual(json.loads(items[1]['input']), question)
        self.assertEqual(items[1]['id'], items[3]['ref'])

    def test_a_long_question_keeps_its_whole_input(self):
        # 2.2.15: a question of several thousand characters, four options with long descriptions, two
        # questions: the input must still parse as JSON, word for word (it was cut at 4000 characters).
        long_q = ' '.join('Finding %d (see ! bash .../capture-backup.sh, "quoted", 30%% done): the update drops it.' % n
                          for n in range(60)) + ' How should it go?'
        question = {'questions': [
            {'header': 'Long one', 'question': long_q, 'multiSelect': False,
             'options': [{'label': 'Option %d (Recommended)' % n, 'description': 'Because ' + 'it matters. ' * 40}
                         for n in range(4)]},
            {'header': 'Second', 'question': 'Which ones? ' + long_q, 'multiSelect': True,
             'options': [{'label': 'Pick %d' % n, 'description': 'detail ' * 30} for n in range(4)]}]}
        self.assertGreater(len(json.dumps(question)), 8000)
        items = self.read([{'type': 'assistant', 'message': {'role': 'assistant', 'content': [
            {'type': 'tool_use', 'id': 'ask-long', 'name': 'AskUserQuestion', 'input': question}]}}])
        self.assertEqual(json.loads(items[0]['input']), question)

    def test_the_question_calls_of_other_agents_are_whole_too(self):
        # 2.2.20: Codex, Copilot and Grok; one pane on a short screen shows a part, so the app needs all of the log.
        question = {'questions': [{'question': 'Which one? ' + 'It matters. ' * 800, 'options': ['Blue', 'Orange']}]}
        with tempfile.TemporaryDirectory() as home:
            for name in ('request_user_input_async', 'request_user_input', 'ask_user', 'ask_user_question'):
                self.assertEqual(json.loads(load(home).tool_item('k', 'c', name, question)['input']), question, name)

    def test_other_tools_are_still_cut(self):
        items = self.read([{'type': 'assistant', 'message': {'role': 'assistant', 'content': [
            {'type': 'tool_use', 'id': 't1', 'name': 'WebSearch', 'input': {'query': 'x' * 9000, 'note': 'y'}}]}}])
        self.assertLess(len(items[0]['input']), 4200)

    def test_only_the_last_text_of_a_turn_ends_it_and_a_notice_is_no_user_item(self):
        """2.3.0: the app takes from "ends" that a question ended a turn, as the notice after it is not in the chat."""
        def said(text, stop):
            return {'type': 'assistant', 'message': {'role': 'assistant', 'stop_reason': stop, 'content': [{'type': 'text', 'text': text}]}}
        notice = '<task-notification>\n<task-id>b1</task-id>\n</task-notification>'
        items = self.read([
            self.user('dig the beds'), said('Digging.', 'tool_use'), said('Want me to plant the beans now?', 'end_turn'), self.user(notice),
            {'type': 'attachment', 'attachment': {'type': 'queued_command', 'commandMode': 'task-notification', 'prompt': notice}},
            said('Counted.', None)])
        self.assertEqual(['dig the beds'], [i['text'] for i in items if i['t'] == 'user'])
        self.assertEqual([('Digging.', False), ('Want me to plant the beans now?', True), ('Counted.', False)],
                         [(i['text'], i.get('ends', False)) for i in items if i['t'] == 'text'])


if __name__ == '__main__':
    unittest.main()

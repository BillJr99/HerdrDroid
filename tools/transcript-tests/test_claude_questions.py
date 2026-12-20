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

    def user(self, text):
        return {'type': 'user', 'message': {'role': 'user', 'content': text}}

    def test_user_numbered_text_is_only_a_user_item(self):
        items = self.read([self.user('1. Review first\n2. Save later')])
        self.assertEqual([i['t'] for i in items], ['user'])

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


if __name__ == '__main__':
    unittest.main()

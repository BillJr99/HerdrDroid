# Golden screen corpus

`<harness>/<case>.screen.txt` is a captured pane screen; `<case>.expected.json` is what the app's parser
(`detectPrompt`, then `Prompt.forCard()`) should show for it: `kind`, `question`, `options`, `multi`.
`GoldenCorpus2212Test` runs every pair. A case with `"review": true` is a live capture nobody has verified:
the test lists it and only checks that it parses. Asserted cases come from existing fixtures whose
tests already pin the same verdict.

Rewrite expected files after a deliberate parser change: `UPDATE_GOLDEN=1 ./gradlew testDebugUnitTest --tests '*GoldenCorpus2212Test*'`
(keeps `review`, `blocked`, `source`; read the git diff afterwards). Add a case: drop the screen in, write
`{"harness": "...", "blocked": true, "review": true, "source": "..."}` as its expected.json, run update mode.

`harness-versions.json` records the harness version each capture came from. `scripts/check-harness-versions.sh`
compares it with the installed versions and exits 1 for every harness that moved ahead; run it before a
harness update reaches the panes, and re-capture or re-verify the corpus when it fails.
Captures must hold no host names, private IPs, home paths, personal names or emails.

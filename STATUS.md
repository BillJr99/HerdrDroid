# hd2217 status summary

## Cards open
- hd2217-drawer-807 [doing] - drawer test blocked on Maven 429, fake command matching fixed
- hd2217-hidden-question [doing] - fix2 complete, not gated

## Maven Central 429
- Blocked: `Could not download nativeruntime-dist-compat-1.0.12.jar`
- Retry-after: ~18h (as of 2026-12-11 18:45 GMT)
- Status: waiting for rate limit to clear

## Hidden-question fix2
- Complete: H1 revealRegion, M1 assertion, L1 val holding, ticking tests
- Commits: `37cf35de1` (fix), `bbcff00de` (tests)
- Remote: `4b9c10b3a` (pass-2 equivalent)
- Gate: chain-hq2 exit 75 (slot busy), never ran

## Drawer fix
- Branch: `drawer-fix-807f6bb4`, HEAD `5ed47cede`
- Added waitUntil for async refreshTmpClose
- Fixed negative test assertions
- Remote: not pushed

## Next actions
1. Wait for Maven 429 to clear, then run drawer tests
2. Trigger gate on hidden-question fix2 (`4b9c10b3a`)
3. Resend lode notice when pane unblocked

## Lode work
- Complete: `9b587c1` (fix1), unpushed, notice blocked
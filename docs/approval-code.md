# The code tool: commands and replies

A server's approval queue can ask for a 6-digit code before it takes an answer, and **Run as me** always does. HerdrDroid sets up the key behind these codes under **Plugins > Approval code**. This page is the contract between the app and the program on the server. The app brings one such program along, [user-totp](../plugins/approval-code/user-totp), and installs it as the [Approval code plugin](../plugins/approval-code/README.md). After that install the app opens the setup by itself if the server has no code yet. The install makes no key: the program makes it on the server when you go on with the setup. A server that already has a program of this kind keeps its own.

The app also brings an approval tool for a server that has none, the [Approval queue plugin](../plugins/approval-queue/README.md).

## The two programs

| Program | Usual name | What the app uses it for |
|---|---|---|
| Approval tool | `user-ask-queue` | Lists requests and takes answers. See [question-cards.md](question-cards.md). |
| Code tool | `user-totp` | Makes the key and says whether one is set up. |

The approval tool checks each code against the key of the code tool. `user-totp check` does that. **Run as me** uses the same command, also on a server without an approval tool. It also works with an older tool that has only `status` in plain lines (`key: present` or `missing`, then `locked out: no` or `yes`) and `check CODE` (`PASS` or `FAIL`). The app can't set up or replace a code with such a tool. See [run-as-me.md](run-as-me.md).

The app finds both programs itself, and there is no name to set. It looks for the usual name, then for the same name without `user-`, in `~/.local/bin`, `~/bin`, `/usr/local/bin`, `/opt/homebrew/bin`, `/usr/bin` and `/bin`, in this order, and not through `PATH`. Then it looks for a program in `~/.local/bin` or `~/bin` whose name ends in `-ask-queue` or `-totp`.

## Rules

- Keys and codes go over standard input and standard output only, never in an argument, a file name, the environment or a log.
- A reply is one JSON object on standard output, with `"v": 1`. A problem is an exit code, with a sentence for people on standard error that holds no key and no code.
- A new key is not active until `confirm` got a right code for it.
- An active key is never shown again, and never replaced without a current code. It leaves the server only through `export`, which needs a current code too.
- Neither program trusts its caller's environment. It takes its home folder from the password database, not from `HOME` or `XDG_*`, and starts other programs by whole path, not through `PATH`. This also holds for the approval tool when it calls the code tool. Otherwise an agent could point them at a key of its own.
- A code is six ASCII digits. Anything else counts as a wrong code.
- `create`, `replace`, `confirm`, `export`, `import` and `forget` refuse to run inside Herdr, tmux or screen, and outside an SSH login.

## Commands

| Command | Standard input | Reply with exit 0 |
|---|---|---|
| `status --json` | nothing | `{"v":1,"code":"none"}`, `{"v":1,"code":"pending"}`, or `{"v":1,"code":"set","id":"ID"}` |
| `create` | nothing | `{"v":1,"key":"KEY","id":"ID","expires":600}` |
| `confirm ID` | the first code from the new key | `{"v":1,"code":"set","id":"ID"}` |
| `replace` | a current code from the old key | the same as `create` |
| `check` | a current code | `{"v":1,"ok":true}` |

`KEY` is base32 without padding, 16 to 128 characters. Codes are the usual ones: SHA-1, 6 digits, 30 seconds. `ID` names the setup, is not secret, and has 1 to 64 letters, digits, `-` or `_`. `expires` is in seconds. A new `create` or `replace` ends an earlier setup that was not confirmed. The old key works until `confirm` succeeds.

### Sharing a key between servers

These are optional. A tool that has them says `"copies": true` in its reply to `info`, next to `"plugin_id":"herdrdroid.approval-code"`. The app offers a copy only between two such tools. `info` reads nothing and changes nothing.

| Command | Standard input | Reply with exit 0 |
|---|---|---|
| `export` | a current code | `{"v":1,"key":"KEY"}` |
| `import` | the key | `{"v":1,"id":"ID","expires":600}` |
| `forget` | nothing | `{"v":1,"ok":true}` |

`export` counts wrong codes together with `check`, and uses up the code. `import` ends with exit 4 and changes nothing if a code is already set up. Otherwise the key waits for `confirm ID` with a code, as after `create`. The new server has no used codes yet, so it takes the code that `export` used, while that is current. The app tries that code once and asks for the next one if it is refused. Here wrong codes count too, because the key already opens another server. `forget` deletes a key that was imported and not confirmed, and no other.

The `id` in `status` is the one of the setup that made the active key. If the connection breaks during `confirm`, the app compares it to learn whether the new key is active.

| Exit | Meaning | What the app does |
|---|---|---|
| 0 | Done | Goes on |
| 2 | Unknown command | Says **Update the approval tool on the server** |
| 3 | The setup is over: too late, or a newer one was started. For `check`: no code is set up | Starts again, or says that no code is set up |
| 4 | `create` or `import`, but a code is already set up | Points to **Replace** |
| 5 | Not from this login | Says so |
| 7 | Wrong, old or used code | Asks for the next one |
| 9 | Too many wrong codes | Says to wait ten minutes |

Any other exit, or a reply that is not this JSON, counts as a tool that needs an update.

## What this does not stop

A program that runs as the same user on the server can read the key file, or start a login of its own. The checks stop an agent that calls the tool from its pane. They do not protect against a program that sets out to get around them. If you need that, run the tool and keep its key under another user.

Servers that share a key share its risks: one stolen key opens all of them, and a code that was used on one server still works on another until it runs out.

## A lost phone

The app can't show the key again. Open a terminal on the server yourself and remove the key there, with `user-totp reset`. Then create a new one in the app.

## Proposed phone approval contract, version 1

This section specifies a future option under **Plugins > Approval code**. Existing installations still use the code flow above. The option starts off for each server. It applies to approval cards only. **Run as me**, setup and key replacement keep their current checks.

With the option on, tap once to approve a routine request. An override needs a strong biometric check, such as a fingerprint. A denial alone needs no code. If the server lacks support, setup is incomplete, a key is unusable or you cancel the prompt, the app offers the existing code box for that server. Cancelling never grants approval. A locked app sends nothing.

### Which server and which key

The queue adds `"answer_signed":1` and `"tool_id":"…"` to `list --json` only when both tools support this version. Keep `batch_code` for older clients. The tool ID identifies this installation of the queue. Generate it independently of the authenticator key, persist it across updates and issue a new one on reinstallation. Never export or copy it with a shared authenticator key.

Each saved server has its own pair of phone keys, even when two servers share an authenticator key. Bind the pair to the saved server ID, tool ID and phone ID. Select the saved server from the card at tap time. Keep this binding and the ordered choices through authentication, even if the user opens another server. Check the tool ID over the same authenticated SSH connection before signing and again before sending. On a disconnect, changed binding or mismatched ID, discard the proof. Send nothing. Explain that setup must be checked and offer manual code entry only after the user checks the destination and its current cards.

Split a batch by the cards' servers, retaining order within each group. Show the server name and the choices each proof covers. Each server gets its own proof. Use one biometric prompt per override key, naming its server. A successful prompt for one key cannot unlock another. Keep failed groups open without repeating successful groups. Prompt for a code separately on each unpaired server.

The filing policy sets the boolean `override` in the stored request before computing its digest. Include the flag in the list and in the digest of the entire record. Only a trusted policy decision of JSON `false` qualifies as routine. Missing, malformed or unknown means override. Leave old records intact so their digests still match. A caller's text, flags, labels and environment cannot select routine. Treat root access, guard bypasses, policy exceptions and edits to rules, hooks, approval tools or service units as overrides. A queue with no trusted classification treats all requests as overrides. Existing prohibitions and terminal-only checks for masked or incomplete commands still apply.

### Pair and remove a phone

All new calls go to the approval tool in an SSH login outside Herdr, tmux and screen. Keep the existing checks on ownership, paths and login. The queue uses the code tool's current code check and shared lockout. Tool and phone IDs are independent random 16-byte values written as 32 lowercase hexadecimal digits. The phone ID identifies one pairing. A display name never identifies a key.

1. The app sends one JSON line to `phone-add -` on standard input. Fields are `v` (1), `tool_id`, `name` (1 to 64 printable characters) and `code` (the current six digits as a string). Check the destination before consuming the code. After successful verification generate two independent random 32-byte keys. Return one JSON line with `v`, `tool_id`, `phone`, `routine`, `override` and `expires` (Unix seconds). The two key fields are standard padded Base64. This SSH response is the only export of these keys. Never export the authenticator seed for pairing.
2. Store each pair under the code key's ownership and path checks, directory mode 0700 and file mode 0600. Mark it pending for ten minutes. A pending pair can only confirm setup. Bind it to the current code key generation. Remove expired pairs. A failed attempt leaves existing phones intact.
3. Import both keys into Android Keystore as nonexportable HmacSHA256 signing keys. Prefer StrongBox when supported. Clear temporary key buffers promptly. Keep keys and proofs out of command arguments, preferences, saved state, backups, logs, notifications and reports. Require an unlocked device for the routine key. For the override key require BIOMETRIC_STRONG for every use, bind the initialized Mac to the prompt's CryptoObject and invalidate the key on new biometric enrollment. Use the code flow if the device cannot enforce the requirements. See [Android key protection](https://developer.android.com/reference/android/security/keystore/KeyProtection.Builder) and [authentication per use](https://developer.android.com/identity/sign-in/biometric-auth#auth-per-use).
4. Send `phone-confirm -` one JSON line with `v`, `tool_id`, `phone`, `routine` and `override`. The last two fields are proof objects as defined below with purpose `confirm`, one per key. Both must match the enclosing IDs and named key. Verify both before atomically activating the pair. Return `v`, `tool_id`, `phone` and `created` (activation time in Unix seconds). The app enables the option only after confirmation. Recover a lost reply by checking status before retrying setup.
5. Per server, show on or off, setup date, **Test** and **Remove**. `phone-list --json` returns `v`, `tool_id` and `phones`, an array of active pairings with `phone`, `name` and `created`. Use `phone-test -` with the confirmation format and purpose `test` for an active pair. Success returns `v` and `ok:true`. A test cannot activate a phone or answer a card.
6. `phone-remove -` takes one line with `v`, `tool_id` and `phone`. Revoke only that pairing and return `v` and `ok:true`, including on repeated removal. A user can remove a lost phone from a terminal over SSH. Removing a pairing in the app or deleting its saved server deletes both local keys. If remote removal cannot be confirmed, say so and offer server-side removal. Renaming a server retains its pair. Restoring a backup requires setup again. Resetting or replacing the active code key revokes every pending and active pair on that server.

### Sign and verify an answer

Use `answer-signed -` with the existing ordered `yes` and `no` groups of `ID:DIGEST` arguments. Expand each group into one decision per request, in argument order. Require 1 to 50 distinct request IDs, each matching `[A-Za-z0-9][A-Za-z0-9._-]{0,63}`. Each digest is 64 lowercase hex digits. Reject an empty group, missing decision, duplicate ID or malformed field. Keep each digest from the tap. A new digest requires a new tap.

Read exactly one UTF-8 JSON object on one line from standard input. Its fields are `v` (integer 1), `phone`, `key` (routine or override), `at` (integer Unix seconds) and `mac` (64 lowercase hex digits). Reject duplicate, missing or additional fields. The command determines the purpose. The server supplies its own tool ID. Neither comes from the proof.

Encode each field as the ASCII decimal byte length of its UTF-8 value, a single ASCII colon and the value bytes. Use minimal unsigned decimal for lengths, time and count. No sign, padding, separators between fields, final newline or JSON quoting. For example, the field `yes` is `3:yes`. Concatenate the following fields in order.

1. Literal `HerdrDroid`, purpose (`answer`, `confirm` or `test`), literal `1`.
2. Tool ID, phone ID, key name, timestamp, number of decisions. Confirmation and test have zero decisions.
3. For each decision append three fields, the lowercase word `yes` or `no`, the request ID and its digest. Use the hex text for IDs and digests, without decoding it.

Compute HMAC-SHA256 over those bytes with the selected raw key. Compare the lowercase hex result using [hmac.compare_digest](https://docs.python.org/3/library/hmac.html#hmac.compare_digest). Verify the phone, key generation, purpose and time window (at most 120 seconds in either direction). Wrong MACs count toward the same lockout as wrong codes. No 30-second wait applies to signed answers.

Under the queue lock, recheck the pairing and each record before deciding anything. An exact record requiring an override anywhere in the group requires the override key for the entire group. Refuse a routine proof for that group before settling any item. Never accept the phone's classification. Reject invalid authorization without changing any decision. A group containing only denials can use the existing denial path.

For an authorized group, use the existing batch answer results and exits. Skip expired, withdrawn, already decided, replaced and terminal-only requests with their individual reasons. Settle each eligible ID and digest once. A replay cannot decide it again. If the connection fails after sending, reread the queue before offering another tap. Never resend an uncertain answer automatically.

### Shared verification vectors

The following JSON uses public synthetic inputs. For key number K, use the 32 consecutive byte values K through K + 31. The number selects test data only. Each row gives the purpose, tool ID, phone ID, key name, time, ordered decision triples and expected MAC. The first row also gives the exact encoded text. Use the same vectors in both implementations.

```json
[
  {"K":0,"purpose":"answer","tool_id":"01010101010101010101010101010101","phone":"03030303030303030303030303030303","key":"routine","at":1800000000,"decisions":[["yes","Q-00000001","aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"]],"mac":"3e368802a4cb869bfb912e70cabf70a141127faabedf10e120a95d3abd0ead89","encoded":"10:HerdrDroid6:answer1:132:0101010101010101010101010101010132:030303030303030303030303030303037:routine10:18000000001:13:yes10:Q-0000000164:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"},
  {"K":32,"purpose":"answer","tool_id":"01010101010101010101010101010101","phone":"03030303030303030303030303030303","key":"override","at":1800000000,"decisions":[["yes","Q-00000001","aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"],["no","Q-00000002","bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"]],"mac":"87c0dac090fa1e7618221db4223e8e7396e73d23724780fc156953a52838ab37"},
  {"K":64,"purpose":"answer","tool_id":"02020202020202020202020202020202","phone":"03030303030303030303030303030303","key":"routine","at":1800000000,"decisions":[["yes","Q-00000001","aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"]],"mac":"7f502a86d17c7710fd26b215d3f4a017113a8f1945ac4267085b93817d1ee95a"},
  {"K":0,"purpose":"confirm","tool_id":"01010101010101010101010101010101","phone":"03030303030303030303030303030303","key":"routine","at":1800000000,"decisions":[],"mac":"6f997f7cf531561032bc2a7b25567e142ffd49c24fe77ef26d0ed571baa886c2"},
  {"K":32,"purpose":"confirm","tool_id":"01010101010101010101010101010101","phone":"03030303030303030303030303030303","key":"override","at":1800000000,"decisions":[],"mac":"7fa08a669c2821bdc9562a5883b54812efc20a210b668f8e952d5e58dce867fb"},
  {"K":32,"purpose":"test","tool_id":"01010101010101010101010101010101","phone":"03030303030303030303030303030303","key":"override","at":1800000000,"decisions":[],"mac":"c038e3c8a8baafae6636f377b6cd676f4c5d206dfb11485edaf9f34742a0bf98"}
]
```

### Acceptance checks

- Freeze the clock at the vector timestamp. Verify both ends against the bytes and MACs above. Reject a changed field, reordered decisions, the other phone, a proof for another purpose or server, and times 121 seconds away. Accept a difference of 120 seconds. Replay a settled answer and verify no second decision.
- Verify that an agent cannot mark its own request routine. Try an override, a missing flag and a mixed group with the routine key. Each must leave every decision untouched. Change a command after a tap and verify that the new digest stays open.
- Pair two servers sharing an authenticator key. Switch servers during the prompt. Verify each receives only its own choices and proof. Reuse an address with a different tool ID and verify no signing or sending. Fail one group and keep only that group's unresolved choices.
- Check activation, pending expiry, separate phones, removal, replacement of the code key and older tools. Confirm the server rejects agent sessions. Check that logs, reports, backups and saved state contain no key material or proofs.
- On an emulator test a routine tap, biometric approval, cancellation, lockout, enrollment change, device lock and app lock. Verify manual fallback and that a cancelled prompt never sends an answer.

The same-user limit described above applies to phone keys too. An application running under the server account can read that account's key files.

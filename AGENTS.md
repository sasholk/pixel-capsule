# Pixel Capsule engineering workflow

Target the live YouTube Music overlay on Pixel 11 Pro. Keep the Olive design and album accent. The demo Activity cannot validate the service. UI copy is Ukrainian.

1. Reproduce first. Extract a regression from the issue, recording or failing trace. State the expected result and which layer can disprove it. Keep user recordings private.
2. Read MOTION.md and the affected service, player and tests. Prefer a failing check before a fix. Split implementation, test author and read-only skeptic when parallel work is available. Assign disjoint files.
3. Use .agents/skills/capsule-motion for Canvas or animation changes. Run .agents/skills/capsule-verification on the candidate. Own all routine testing. Never ask the owner to operate a phone as a substitute for an available test.
4. Independently review the diff with .agents/skills/capsule-review. For workout storage, also use the read-only agent .claude/agents/workout-data-guard.md. Reproduce concerns, fix confirmed defects and rerun affected checks. Keep incremental commits and verify remote SHA and CI results after pushing.
5. Report evidence by layer and revision. Label blocked checks and unverified device-specific behavior. Keep a failed candidate out of releases. Never add private media, keystores, credentials or raw notification text to Git or test uploads.

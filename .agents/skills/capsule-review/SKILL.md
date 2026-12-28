---
name: capsule-review
description: Perform an independent skeptical review of a Pixel Capsule change and its test oracle.
---
Read the base-to-head diff and tests before the implementation summary. Do not edit during review.

- Try to falsify one assumption per change. Would the test pass with the feature disabled, wrong media package, shade still closed or a duplicate overlay? Distinguish system actions from simulated state.
- Trace pause during an open shade, resume under QS, revoked permissions, lock, repeated bind, interruption during a resize and delayed callbacks after teardown. Check main-thread work and allocations per frame.
- Verify test-only controls require debug mode, private media cannot enter artifacts and no broader permission has slipped in.
- Return findings ordered by impact with path, trigger, observed or inferred outcome, smallest test and confidence. Mark unsupported hypotheses separately. Require fresh evidence after changes and note gaps even when no blocker is found.

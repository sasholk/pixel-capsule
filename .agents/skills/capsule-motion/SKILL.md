---
name: capsule-motion
description: Check Player motion, rendering, gesture interruption and frame pacing for Pixel Capsule.
---
- Compare the live Player with MOTION.md. Verify one cover, constant camera anchor, readable title truncation, no hitbox left behind after collapse, no transparent area swallowing touches after removal.
- Run checkState. Sample opening and reversal at each offset on 60, 90 and 120 Hz grids. Assert continuity, bounds, monotone alpha, endpoint geometry and cancellation identity. These are simulated inputs only.
- Run the emulator flow and inspect compact, expanded and interrupted captures. Compare identical density, dimensions and API. Check the drawn frames, not just the final open flag. A missing transition, repeated cover, clipped controls or stale window blocks release.
- For performance work, use a hardware-backed device and FrameTimeline/Perfetto over repeated open/close cycles, inspect missed deadlines and p50/p95/p99. Compare to the same device and refresh rate. Do not infer device FPS from software emulation or draw callbacks. Respect disabled animation settings.

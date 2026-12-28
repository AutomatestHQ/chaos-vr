<!-- SPDX-License-Identifier: MIT -->
# ADR-017: Tier-2 On-Phone Portable Survival VR Engine & Local 0600 .cvrmc BYOA 16-Character Official .jar Baker

- **Status:** Accepted (`Wave W9` / `[CVR-MCVR-E1]`)
- **Decision:**
  1. Provide a clean-room MIT C++20/Kotlin **Portable Survival VR Engine** (`voxel_survival_sim.hpp`, `MinecraftSurvivalVrSpec.kt`) for offline play away from the companion host: `16x64x16` greedy face-culled chunks (`5`-chunk radius `<= 400k` tris/eye), `1/60 s` AABB player physics with sneak ledge-fall protection, `20` HP / `20` hunger / `20` armor, `24,000`-tick day/night cycle + bed sleep, `2x2` & `3x3` crafting + furnace smelting progression, and all **16 canonical character/mob bone rigs** (`Steve`, `Alex`, `Creeper`, `Zombie`, `Skeleton`, `Spider`, `Enderman`, `Villager`, `Iron Golem`, `Tamed Wolf`, `Pig`, `Cow`, `Sheep`, `Chicken`, `Piglin`, `Ender Dragon`).
  2. `chaos-vr-baker` BYOA helper (`minecraft_byoa_baker.py`) validates the family's locally owned Official Minecraft `1.21.4.jar` on the host workstation, extracts official entity/block/item textures into a local-only `0600` HMAC-SHA256 `.cvrmc` archive (`redistribution_forbidden=True`, git-worktree output blocked), and supports local transfer to `/sdcard/Android/data/org.automatest.chaosvr/files/BYOA/`. Public git/CI builds run `100%` on `CC0-1.0` procedural UV debug atlases (`0` Mojang bytes).

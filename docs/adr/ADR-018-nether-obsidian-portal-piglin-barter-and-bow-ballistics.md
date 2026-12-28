<!-- SPDX-License-Identifier: MIT -->
# ADR-018: Nether Dimension 4x5 Obsidian Portal Warp, Piglin Gold Bartering & Bow/Armor Combat

- **Status:** Accepted (`Wave W10` / `[CVR-MCVR-NETHER-E1]`, sequenced after Wave W9 `#56`)
- **Context:** Extends `Chaos VR` Portable Survival VR (`#56`) with ranged combat, armor damage mitigation, and Nether dimension progression while preserving `0` Mojang bytes in git (`MIT` + `CC0-1.0` CI fallback + local `.cvrmc` BYOA asset mounting) and WCAG 2.3.1 `<= 3.0 Hz` flash-safe portal transitions. Companion WebGL2 preview parity remains follow-on integration work outside this core simulation module.
- **Decision:**
  1. **Bow & Arrow Quadratic Draw-Tension Ballistics & Armor/Shield Mitigation (`nether_and_bow_combat.hpp`, `NetherAndCombatVrSpec.kt`):** Implement quadratic draw-tension curve (`t = clamp(pull_s, 0, 1)`, `f = (t^2 + 2t)/3`, `v0 = 6.0 + 24.0*f m/s`), `60 Hz` parabolic arrow gravity (`-20 m/s^2`) + `0.995` aerodynamic drag, `100%` frontal `SHIELD` block deflection, and `0..20` armor reduction (`4%` per armor point up to `80%`, overflow-safe `double`/`long` math).
  2. **Working `4x5` Obsidian Nether Portal & `1:8` Coordinate Warp:** Validate `4x5` `OBSIDIAN` frames (`2x3` interior `AIR` ignited via `FLINT_AND_STEEL`, corners optional), run an `80`-tick (`4.0 s @ 20 TPS`) WCAG-2.3.1-compliant smooth portal fade (zero rapid strobing), scale coordinates `1:8` (`Overworld -> Nether` `* 0.125`, `Nether -> Overworld` `* 8.0`), and forbid Bed sleep inside the Nether (`canSleepInDimension`).
  3. **Nether Blocks & Piglin Gold-Helmet/Ingot Bartering:** Support `NETHERRACK`, `SOUL_SAND` (`0.40x` walk speed factor), `GLOWSTONE`, and `PIGLIN` AI (aggro-neutral when player wears a `GOLD_HELMET`; barters `GOLD_INGOT` for `ENDER_PEARL x2`).

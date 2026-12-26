# Fonts & artwork — sources and licenses

## Fonts (SIL Open Font License 1.1)

The TELEVAULT entry experience (welcome / onboarding / auth screens) uses two
open-license families, downloaded from the `google/fonts` GitHub repository and
instanced from their variable originals to static weights with fonttools
(`res/font/`):

| Family | Role | Source in google/fonts | Static weights shipped |
|---|---|---|---|
| Manrope | Text/UI face | `ofl/manrope/Manrope[wght].ttf` | Regular 400, Medium 500, SemiBold 600, Bold 700, ExtraBold 800 |
| Space Grotesk | Display/headline face | `ofl/spacegrotesk/SpaceGrotesk[wght].ttf` | Medium 500, Bold 700 |

Full OFL 1.1 texts (including copyright notices) ship with the app in
`app/src/main/assets/fonts/OFL-manrope.txt` and `OFL-spacegrotesk.txt`.
Both families are freely usable, embeddable and redistributable under the OFL;
the reserved font names must not be sold standalone (not applicable here).

The rest of the app keeps the platform sans (`ui/theme/Type.kt`) unchanged.

## Artwork (original, generated for TELEVAULT)

Six 3D-style illustrations were generated specifically for this project
(2026-12-26, AI image generation, `drawable-nodpi/`, optimized to WebP).
They are **not** stock imagery and contain no third-party brand artwork,
characters or logos; in-app use is unrestricted.

| File | Subject | Pixels | Size |
|---|---|---|---|
| `tele_vault_welcome.webp` | Glass cloud-vault orb over orbital rings | 1080×905 | ~56 KB |
| `tele_vault_cloud.webp` | Glass cloud over layered folders (onboarding 1) | 720×1080 | ~40 KB |
| `tele_vault_shield.webp` | Glass shield, glowing keyhole, orbital ring (onboarding 2) | 1080×1080 | ~56 KB |
| `tele_vault_media.webp` | Floating photo/video/music glass cards (onboarding 3) | 1080×720 | ~35 KB |
| `tele_vault_door.webp` | Circular vault door, light spill, file cards (onboarding 4) | 1080×720 | ~50 KB |
| `tele_vault_emblem.webp` | Shield + keyhole emblem in a broken orbital ring (login header) | 1080×1080 | ~68 KB |

Deliberately lightweight: no real-time 3D scene is rendered. Orbital rings,
particles and glows around the artwork are drawn natively in Compose Canvas
(`OrbitalRings`, `ParticleField`) and freeze under reduced motion. The small
shield emblem used in the wordmark/success overlay is also drawn in code
(`TeleVaultEmblem`), so it stays crisp at every size.

The multicolour "G" on the Google button is drawn with Canvas primitives in
Google's brand colours (as before this redesign). If the project owner
supplies Google's official artwork asset, swap it in at `GoogleGMark` in
`LiquidAuthChrome.kt` — no other change needed.

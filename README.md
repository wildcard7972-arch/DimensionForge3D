# DimensionForge 3D

A small, AI-controllable 3D scene tool for Android 12+ (arm64-v8a), built for the *Dimension Zero* series.
Kotlin, Jetpack Compose and Google Filament.

**Status: 0.1.0, first build.** The `core` module (commands, IK, cloth, persistence, bridge) has unit
tests, and CI renders the test scene on an Android 12 emulator. Not yet fully checked on a physical phone.

## Install
1. GitHub → **Actions** → **Build APK** → newest green run.
2. Under **Artifacts**, download `DimensionForge3D-arm64-debug` (sign in required; it is a `.zip`).
3. Unzip, open the `.apk`, and allow "Install unknown apps" when asked.

Pushing a tag such as `v0.1.0` also attaches the APK to a GitHub Release.

Each CI run signs with a fresh debug key, so Android may refuse to update over an older build.
Uninstalling first **deletes saved scenes and imports**.

## Drive it from an AI agent
The bridge listens only on `127.0.0.1:8765`. The token is on the app's **Bridge** tab.
Run the agent on the phone (for example in Termux), or from a computer over USB:

    adb forward tcp:8765 tcp:8765
    python3 scripts/smoke_test.py --token YOUR_TOKEN --render

| Route | Use |
|---|---|
| `GET /health` | no token; liveness |
| `GET /state` | scene state |
| `POST /command` | `{"command": "...", "params": {...}, "id": 1}` |
| `GET /ws?token=...` | WebSocket, same JSON messages |

Send the token as `X-DF-Token` or `Authorization: Bearer`. Requests with an `Origin` header are refused.

## Commands
Units are metres, degrees and frames. Y is up. Vectors are `[x, y, z]`.

| Command | Parameters |
|---|---|
| `get_scene_state`, `list_commands`, `new_scene`, `undo`, `redo` | none |
| `save_scene`, `load_scene` | `name` (load also accepts an inline `scene`) |
| `capture_preview` | `frame`, `width`, `height` → `png_base64` |
| `render_sequence` | `start`, `end`, `width`, `height` → `job` |
| `get_render_status`, `cancel_render` | `job` |
| `set_timeline` | `fps` (24 or 30), `duration_frames`, `current_frame` |
| `spawn_asset` | `asset` (`builtin:rig`, `file:x.glb`, ...), `id`, `position`, `rotation`, `scale` |
| `transform_object` | `id`, `position`, `rotation`, `scale`, `frame` |
| `delete_object` | `id` |
| `scatter_instances` | `asset`, `count`, `center`, `radius`, `seed`, `min_scale`, `max_scale`, `prefix` |
| `pose_bone` | `id`, `bone`, `rotation`, `frame` |
| `set_ik_target` | `id`, `bone` (e.g. `hand_R`), `target`, `pole`, `clear` |
| `set_expression` | `id`, `preset` or `weights`, `intensity`, `frame` |
| `set_material` | `id`, `mesh`, `base_color`, `roughness`, `metallic`, `base_color_map`, `normal_map`, `roughness_map`, `metallic_map` |
| `set_skin_shader` | `id`, `mesh`, `sss`, `toon`, `toon_steps`, `rim`, `sss_color`, `enabled` |
| `set_camera` | `position`, `target`, `lens_mm`, `aperture`, `dof`, `focus_distance` |
| `animate_camera` | `keys`: list of `{frame, position, target, lens_mm, ...}` |
| `set_camera_shake` | `amplitude`, `frequency`, `seed` |
| `add_light`, `remove_light` | `id`, `type`, `color`, `intensity`, `position`, `direction`, `falloff`, `cone_deg` |
| `set_fog` | `enabled`, `density`, `color`, `start`, `height_falloff` |
| `set_environment` | `name`: `night_bungalow` or `empty` |
| `set_wind_physics` | `direction`, `strength`, `gust`, `stiffness`, `gravity` |
| `pin_cloth_vertices` | `id`, `indices` or `preset` (`top_row`, `top_corners`, `left_edge`, `none`) |

Expression presets: `neutral smile angry surprise scared viseme_A viseme_E viseme_I viseme_O viseme_U viseme_MBP`.

## Limits of this MVP
- Built-in rig and bungalow are blocky placeholders generated in code. Import your own `.glb` for hero assets.
- Imports must be self-contained `.glb` (or `.gltf` with embedded data).
- Expressions on imported characters need morph targets named `jawOpen`, `smile`, `browDown`, `browUp`,
  `mouthWide`, `mouthPucker`, or pass your own names in `weights`.
- IK is exact for rigs without joint rest rotations (like the built-in one); others are approximate.
- "SSS" is wrapped lighting with a tinted terminator, not true subsurface scattering.
- `set_material` and the skin shader replace a mesh's original material; add `base_color_map` to keep a texture.
- Cloth has no self or object collision, only a floor.
- IBL is a generated night gradient. No HDRI import yet.
- Export is PNG frames to `Pictures/DimensionForge/<job>/`, without audio or video encoding. Keep the app open.

## Develop
    ./gradlew :core:test            # logic tests, no Android device needed
    ./gradlew :app:assembleDebug    # needs Android SDK 36 and JDK 17
    ./gradlew :core:run              # headless bridge on a computer

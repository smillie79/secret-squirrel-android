# Secret Squirrel — brand and graphic asset brief

> **Delivered kit (2026-12-21):** a first complete design package has been received.
> Its palette, mascot cast and assets are recorded below and supersede the earlier
> concept notes in this brief where they differ.

**Purpose:** a concrete checklist for drawing, exporting and handing over the visual
assets for Secret Squirrel 1.0.

## Delivered palette and mascot cast

**Delivered colour tokens** (`android/res/values/ss.xml` and `values-night/ss.xml`):

| Token | Light | Night |
|---|---|---|
| `ss_background` | `#FAF9F5` | `#0C2024` |
| `ss_text` | `#122E32` | `#F4F8F5` |
| `ss_secondary` | `#506468` | `#B3CAC9` |
| `ss_incoming` | `#E8EEEB` | `#20383D` |
| `ss_outgoing` | `#006859` | `#7FE5CB` |
| `ss_on_outgoing` | `#FFFFFF` | `#082D29` |
| `ss_honey` | `#FFDA95` | `#FFDA95` |
| `ss_action` | `#FFBA66` | `#FFBA66` |

Message text token is `18sp`; timestamp token is `13sp`.

**Mascots and roles**

| Character | Role | Delivered assets |
|---|---|---|
| **Shadow** | Welcome and primary launcher icon | `brand/shadow.png`, `brand/play-shadow.png`, `drawable-nodpi/ss_shadow.webp`, `mipmap-*/ss_shadow*` |
| **Pip** | Chats | `brand/pip.png`, `brand/play-pip.png`, `drawable-nodpi/ss_pip.webp`, `mipmap-*/ss_pip*` |
| **Chatter** | Sample conversation avatar | `brand/chatter.png`, `brand/play-chatter.png`, `drawable-nodpi/ss_chatter.webp`, `mipmap-*/ss_chatter*` |
| **Dash** | Calls | `brand/dash.png`, `brand/play-dash.png`, `drawable-nodpi/ss_dash.webp`, `mipmap-*/ss_dash*` |
| **Professor** | Settings | `brand/professor.png`, `brand/play-professor.png`, `drawable-nodpi/ss_professor.webp`, `mipmap-*/ss_professor*` |
| **Vix** | Privacy | `brand/vix.png`, `brand/play-vix.png`, `drawable-nodpi/ss_vix.webp`, `mipmap-*/ss_vix*` |

**Delivered Android resources** (`android/res/`, merged into `app/src/main/res/`):
28 white outline VectorDrawables plus `ss_mono` and `ss_notification`, six WebP
portraits, six adaptive icons at `mipmap-anydpi-v26` and `-v33` plus all density PNGs,
and `values/ss.xml` / `values-night/ss.xml`. The delivered screens are six screens in
light and dark (Welcome, Chats, Conversation, Calls, Settings, Privacy) as 1170×2532
PNGs and editable SVGs. All XML files validate; no secrets or personal data are present
in the package. The earlier concept palette and flat-style notes below remain as
background only.

**Brand idea:** a calm, clever little squirrel guarding a locked acorn box. Cute and
friendly, but serious about privacy. Warm woodland colours, rounded shapes, quiet
confidence.

**Do not use:** hacker/cyber stereotypes (hoodies, matrices, padlocks made of binary),
military or weapon imagery, any internal codename or personal story about the name,
existing brand mascots, or third-party logos.

---

## 1. Logo and wordmark

| Asset | File | Notes |
|---|---|---|
| Primary logo (stacked) | `logo-primary.svg` / `.png` | Squirrel mark above the wordmark "Secret Squirrel" |
| Horizontal wordmark | `logo-horizontal.svg` / `.png` | Mark to the left of "Secret Squirrel" |
| Monogram | `monogram-ss.svg` / `.png` | Rounded acorn or speech bubble containing "SS" or the squirrel silhouette |
| One-colour dark | `logo-dark.svg` | For light backgrounds (ink `#1B2A22`) |
| One-colour light | `logo-light.svg` | For dark backgrounds (cream `#F7F4EA`) |
| Favicon / web | `favicon-32.png`, `favicon-128.png` | Bird's-eye readable at 16–32px |

**Wordmark style:** friendly rounded lettering, slightly wide tracking, sentence case
"Secret Squirrel". No gradients, no drop shadows. The squirrel mark should read at
24px; simplify details at small sizes.

---

## 2. Colour palette

Use exactly these tokens so the app, store screenshots and illustrations match.

| Name | Light | Dark | Use |
|---|---|---|---|
| Cream / background | `#F7F4EA` | `#0E1713` | Main background |
| Surface | `#FFFFFF` | `#16241D` | Cards, sheets, input bars |
| Surface alt | `#EFE8D8` | `#1E3027` | Secondary fills |
| Forest ink | `#1B2A22` | `#F3F0E6` | Primary text |
| Muted moss | `#56655C` | `#A8B8AE` | Secondary text |
| Fern green | `#2F6B4F` | `#8FD3A8` | Primary action, active states |
| Acorn gold | `#B87628` | `#E8B86D` | Accent, timer rings, highlights |
| Leaf mint | `#2F7D57` | `#8FD3A8` | Secure / verified / delivered |
| Amber warning | `#9A6216` | `#F0C36A` | Key change, offline |
| Coral danger | `#B83B32` | `#F08A7A` | Decline, delete, block |
| Squirrel fur | `#B87A4B` | `#D19A6A` | Mascot body |
| Squirrel belly | `#F1D7B5` | `#E9CFAF` | Mascot belly / muzzle |
| Divider | `#E2D9C7` | `#2A3E33` | Hairlines |

**Colour rules**

- Roughly 70% background/cream, 20% forest/fern, 10% acorn gold and accents.
- Never rely on colour alone for meaning. Use icons and labels.
- Keep large flat fills; avoid glossy gradients, neon, or purple/blue "cyber" palettes.

---

## 3. Typography

- UI font: Android system sans-serif (Roboto). No custom body font needed.
- Sizes: 28sp screen title, 20sp section heading, 16sp body/message/button, 12–13sp
  captions, 20–28sp timers with tabular numerals.
- Wordmark: custom rounded lettering for the logo only; supply as SVG/PDF outlines.
- Minimum body size 14sp; all text must survive 200% font scaling.

---

## 4. Mascot

**Character sheet**

- A small squirrel about 2.5 heads tall, round head, soft curled fluffy tail, acorn-
  brown fur (`#B87A4B`), cream belly/muzzle (`#F1D7B5`), dark ink eyes and nose, simple
  small smile.
- Wears a leaf-green scarf or collar (`#2F6B4F` / `#8FD3A8`) with a tiny brass acorn
  lock or little key hanging from it.
- Rounded paws, no sharp claws, no teeth showing, no weapons.
- Expressions: calm, curious, friendly, reassuring, slightly mischievous but never
  scary. Avoid exaggerated cartoon eyes or adult humour.

**Required poses** (SVG source + transparent PNG exports)

| Filename | Pose | Used on |
|---|---|---|
| `mascot-welcome.{svg,png}` | Sitting, holding a sealed cream envelope with a brass acorn lock | Welcome / onboarding (S02) |
| `mascot-nest.{svg,png}` | Curled in a leafy nest beside a small mailbox | Chats empty state (S07) |
| `mascot-lock.{svg,png}` | Sitting next to a closed acorn-shaped padlock, tail wrapped around | App lock setup (S04), unlock (S06) |
| `mascot-save-copy.{svg,png}` | Packing photos and little acorn keepsakes into a satchel | Save a copy / export (S26). The old recovery-kit art is retired — Secret Squirrel has no recovery. |
| `mascot-clean-box.{svg,png}` | Closing an empty acorn box gently | Delete identity (S27) |
| `mascot-camera.{svg,png}` | Holding a small camera, one leaf over the lens | Camera permission (S28) |
| `mascot-mic.{svg,png}` | Speaking into a tiny acorn microphone | Microphone permission / voice note (S28, S11) |
| `mascot-bell.{svg,png}` | Beside a small lantern or bell, waving | Notifications permission (S28) |
| `mascot-shield.{svg,png}` | Wrapped in a ribbon around an acorn lock, or holding a small shield with a leaf | Security explainer (S23), verification (S19) |
| `mascot-offline.{svg,png}` | Sitting with a small lantern and a sleeping cloud/leaf, calm | Offline state (S30) |
| `mascot-empty-search.{svg,png}` | Peeking through a magnifying glass or leaf | Empty search/blocked list (S24) |
| `mascot-call.{svg,png}` | Holding a tiny acorn telephone or sitting beside a softly glowing acorn | Call waiting/connecting (S17/S18) |

Optional small facial variants for call avatars and empty states:
`mascot-face-happy`, `mascot-face-calm`, `mascot-face-curious`.

---

## 5. App icon and store graphics

### Android adaptive icon

- Foreground layer: 108dp × 108dp, artwork within the central 66dp safe zone. Simple
  squirrel head/tail silhouette or acorn + lock mark; must read at 48dp.
- Background layer: solid deep forest (`#0E1713`) or cream (`#F7F4EA`), not a busy
  pattern.
- Monochrome layer: single-colour squirrel/acorn mark (white on transparent) for
  Android 13+ themed icons.
- Legacy round/rounded-square icons: 48/72/96/144/192dp PNG.
- Play Store icon: `play-icon-512.png`, 512×512, 32-bit PNG with alpha allowed for Play
  (opaque square with rounded corners baked is preferred).

### Play Store graphics

| Asset | Size | Notes |
|---|---|---|
| Feature graphic | 1024×500 PNG | Squirrel mascot with lock/acorn and wordmark on forest/cream, safe text away from edges, no device frames |
| Phone screenshots | 1080×1920 PNG (at least 4, ideally 8) | See screenshot list below |
| Promo video (optional) | 30–60s | Simple motion of mascot and message bubbles; optional |

### Screenshot plan

Use the dark theme first (or consistent mixed theme) with clean demo conversations
between "Alex" and "Sam" and demo avatars. Every screenshot must be a real app screen
using the actual design system, with a short caption bar in the store image if
desired.

1. Chats list with a few conversations (clear preview of a voice note and photo).
2. Conversation with text bubbles, a photo, a voice note bubble and delivery ticks.
3. Voice memo recording state (timer, waveform, stop/send).
4. Photo from camera / photo preview with caption.
5. Voice call screen with encrypted indicator.
6. Video call screen (self-view PiP, clear encryption strip).
7. Safety number / verified contact screen.
8. Settings or security explainer screen.

---

## 6. In-app icon set

24×24dp grid, 2dp rounded stroke, rounded caps/joins. Deliver each as:

- Vector drawable / SVG (`ic_<name>.svg`)
- 24dp and 48dp PNG in light and dark ink where useful

**Priority 0 (required v1)**

`chat`, `chat-filled`, `qr-code`, `settings`, `gear-acorn`, `search`, `back`, `close`,
`more`, `send`, `paperclip`, `camera`, `image`, `file-document`, `microphone`,
`microphone-off`, `voice-note`, `play`, `pause`, `stop`, `trash`, `re-record`,
`phone`, `phone-off`, `video`, `video-off`, `speaker`, `earpiece`, `mute`, `unmute`,
`lock`, `unlock`, `shield-verified`, `shield-unverified`, `warning-key-changed`,
`clock-disappearing`, `check`, `double-check`, `clock-sending`, `retry`, `copy`,
`share`, `save`, `block`, `unblock`, `edit-profile`, `save-copy`, `report`, `avatar-squirrel`,
`offline-cloud`, `key`, `acorn-lock`, `pin-dot`, `backspace`.

**Priority 1**

`flip-camera`, `flash`, `keypad`, `headset`, `wifi`, `signal-weak`, `download`,
`open-external`, `info`, `help`, `privacy-shield`, `mute-bell`, `bell`, `hide-preview`,
`read-receipt-check`, `group-placeholder`, `filter`, `pin`, `star`.

---

## 7. Empty-state and in-app illustrations

All illustrations are flat vector, same palette and line weight, with generous
whitespace. Sizes are recommended display widths; provide SVG + 2× PNG (or 3× for
small).

| Asset | Size | Where |
|---|---|---|
| `empty-chats.svg` | 320×220 | S07 Chats empty state |
| `empty-search.svg` | 240×160 | Search with no results (future) |
| `empty-blocked.svg` | 260×170 | S24 Blocked contacts empty |
| `offline-banner.svg` | 64×64 (optional) | S30 offline banner or illustration |
| `secure-hero.svg` | 360×220 | S23 Security explainer header |
| `verify-hero.svg` | 320×200 | S19 header illustration |
| `welcome-hero.svg` | 360×260 | S02 Welcome hero (can reuse mascot-welcome) |
| `save-copy-hero.svg` | 320×200 | S26 Save a copy (repurposes the retired recovery art) |
| `lock-hero.svg` | 280×200 | S04 / S06 App lock |
| `delete-hero.svg` | 280×180 | S27 Delete confirmation |
| `call-hero.svg` | 300×200 | Call connecting placeholder |

---

## 8. Default avatar set

12 circular avatars, 160×160px exports plus vector source, selectable in S03/S25:

- Four squirrel expressions on different leaf/acorn backgrounds
- Four acorn/leaf/forest badges (no animal)
- Four simple geometric woodland badges (stump rings, fern, mushroom, moon)

Each avatar is legible at 36dp and has a clear light rim. No real photos, no text, no
identifiable people.

---

## 9. Small in-app graphic assets

| Asset | Format | Notes |
|---|---|---|
| Squirrel mark for top bar | SVG 24–28dp | Simplified silhouette/face, one colour |
| Notification icon | 24dp white PNG/vector, transparent | Monochrome squirrel head or acorn lock; Android requires white-on-transparent |
| Adaptive icon foreground | SVG/PNG 108dp | 66dp safe zone |
| Adaptive icon background | Solid or subtle leaf texture | Keep simple in dark/light variants |
| Monochrome icon | SVG/PNG | Single colour for themed icons |
| Leaf/acorn chat background | Seamless tile, 512×512 PNG/SVG | Very subtle, 3–5% opacity; must not hurt readability |
| Verified badge | SVG 16–20dp | Green shield with leaf tick; also unverified and warning variants |
| Delivery tick set | SVG 16dp | Clock, single tick, double tick, double tick secure |
| Waveform kit | SVG/CSS spec | 32 rounded bars; sizes and colours for idle, recording, playing |
| Call pulsing ring | Vector or Lottie/AnimatedVector | Calm slow pulse, respects reduced motion |
| Splash icon | 288dp/512dp PNG + vector | Android 12 splash uses adaptive icon foreground |
| Onboarding step dots | 8dp circles | Simple; no asset needed beyond tokens |
| App-store feature graphic | 1024×500 PNG | Mascot + wordmark + short line "Private chats, calls and voice notes." |

---

## 10. File naming, formats and handoff

**Naming**

- Lowercase kebab-case: `mascot-welcome.svg`, `ic-microphone.svg`,
  `empty-chats.png`.
- Include density/size in exported PNGs where relevant, e.g.
  `ic-microphone-24.png`, `ic-microphone-48.png`, `play-icon-512.png`.

**Formats**

- **Source:** SVG (preferred) or Figma/Illustrator/Affinity source files.
- **Android vectors:** SVG or Android VectorDrawable XML; no embedded bitmaps, no
  gradients, simple paths only.
- **PNG exports:** transparent background where appropriate; sRGB; no interlacing;
  provide @1x/@2x/@3x or equivalent pixel sizes.
- **Play assets:** exact dimensions listed above, under file-size limits, no alpha
  issues on screenshots.

**Folder layout for handoff**

```
brand/
  logo/
  mascot/
  icons/
  illustrations/
  avatars/
  store/
  app-icon/
```

**Priority order for drawing**

1. App icon + logo/wordmark + mascot character sheet
2. P0 icon set and notification icon
3. Welcome, empty chats, lock, save-a-copy and delete illustrations
4. Voice memo / camera / microphone / call UI state graphics
5. Play feature graphic and screenshot templates
6. Avatar set, pattern and P1 icons

---

## 11. Acceptance checklist

- Icon and mascot read clearly at 24–48dp.
- Every icon has a consistent stroke width and rounded style.
- Light and dark theme contrast checks pass (4.5:1 body text, 3:1 large text/icons).
- No text baked into icons or illustrations.
- No third-party logos, stock characters or unlicensed fonts.
- No personal names, service URLs, internal notes, IP addresses or secrets anywhere in
  artwork or metadata.
- All illustrations use the shared palette and have breathing room for text at 200%
  font scale.
- Asset filenames match the handoff list and are grouped by folder.

# Secret Squirrel — UI and UX specification

**Status:** design brief for version 1.0
**App name:** Secret Squirrel
**Package:** `au.com.whiterabbit.secretsquirrels`

> **Implementation status (0.5.8, 49).** Messaging, calls, Top Secret, the LoRa testing
> slice, the cream-and-forest palette and the default Full Squirrel look are implemented.
> Nearby-first phone-to-phone carrying is in a carry-enabled testing candidate; its
> physical two-phone testing is planned and has not yet been run. The 0.2.8 caveat below
> is historical.
>
> **0.2.8 implementation caveat (historical).** This is the target design brief. In 0.2.8 the
> message relay, E2EE transport and calls are not connected; any copy below claiming
> operational end-to-end encryption or peer-to-peer calls is target copy for 0.3.0 and
> must not be shown as current capability. Implemented 0.2.8 trust labels are:
> **Unverified identity**, **Signed profile**, **Verified contact**, and
> **Identity changed — verification required**.

This document defines the complete screen set, flows, visual language, copy tone and
accessibility expectations so artwork and assets can be produced before the messaging
and media code is written.

> **Delivered design kit (2026-12-21).** The first visual pass has been received.
> Its palette (`ss.xml` light/night), teal and honey colours, detailed squirrel mascots
> (Shadow, Pip, Chatter, Dash, Professor and Vix) and **Chats / Calls / Settings**
> navigation supersede the early palette and Invite-tab assumptions in sections 2–3
> where they differ. The remaining screen specifications S01–S30 still govern the
> screens and states that have not yet been drawn; open reconciliation items remain for
> the next design pass. Screen implementations extend the avatar system with uploaded
> photos (512 px centre-cropped JPEG, encrypted at rest). There is no way
> to add or message a Comsend contact; ones saved by 0.4.9 or earlier are read-only. Friends only is on by default in Settings → Privacy
> & security; contact rows show Friend / Invited / "Friends only · can't connect";
> Contact settings has a Friend switch and the Invite screen shows an expiring,
> revocable invite link with Copy/Share/Revoke controls.

---

## 1. Product feel

Secret Squirrel should feel like a small, friendly woodland creature quietly guarding a
locked box. It is a privacy tool, but it should not look like a hacker terminal or a
government warning screen.

**Design principles**

1. **Cute, calm, trustworthy.** Warm cream, forest green, acorn gold and soft rounded
   shapes. The mascot is a small squirrel with a neat little key or acorn lock. Cute,
   never childish or noisy.
2. **Privacy visible at a glance.** Every important screen shows a simple state:
   locked, encrypted, verified, sending, delivered, or waiting for connection.
3. **Plain English first.** Say "Only you and Alex can read this" rather than protocol
   names or acronyms. Technical detail lives in the security explainer.
4. **Easy to read and tap.** Large text, high contrast, generous spacing, 48dp minimum
   touch targets, one clear primary action per screen.
5. **No dark patterns.** No confusing toggles, no hidden retention, no pre-ticked
   sharing, no contact upload, no advertising or tracking copy. Destructive actions
   explain exactly what will be erased.
6. **Quiet by default.** Minimal notifications, hidden message previews by default,
   no read receipts unless the user turns them on, and disappearing messages available
   from every conversation.
7. **Honest reassurance.** Never claim "unhackable", "100% anonymous" or "military
   grade". Say "end-to-end encrypted", "no server archive" and "messages are deleted
   from the relay after delivery or expiry".

**Voice and tone**

- Warm, brief, direct. Speak to the user as "you".
- Use "messages", "photos", "voice notes", "files", "calls" — not "envelopes",
  "blobs", "ciphertext" or "ratchet".
- Use sentence case for buttons and labels: "Send voice note", "Show my code".
- Errors say what happened and what to do next.

---

## 2. Navigation map

### Bottom navigation (three destinations — delivered design)

| Tab | Icon | Purpose |
|---|---|---|
| Chats | speech bubble with a small tail curl | Conversation list and unread messages; compose button opens Find someone / Invite / Scan |
| Calls | phone handset inside a rounded acorn shape | Local-only call history (never uploaded) and new call |
| Settings | rounded gear or acorn | Profile, privacy, lock, security, help |

A small lock badge appears on the tab bar when app lock is on. The Invite/My code
screen (S08) is reached from the Chats compose button, the search surface and Settings,
so the delivered three-tab navigation is kept.

### Pushed / full-screen screens

- Onboarding flow (S02–S05; S05 is a one-tap local-only notice, no recovery)
- App lock / unlock (S06)
- QR scanner (S09)
- Conversation (S10)
- Voice memo recorder (S11, sheet over conversation)
- Camera (S13) and preview (S13b)
- Attachment preview (S14)
- Media viewer (S15) and document viewer (S16)
- Incoming, outgoing and active voice call (S17)
- Video call (S18)
- Safety number / verify contact (S19)
- Contact / chat settings (S20)
- Disappearing messages selector (S21, bottom sheet)
- Security explainer (S23)
- Blocked contacts (S24)
- Edit profile (S25)
- Save a copy / export (S26)
- Delete identity / wipe data (S27)
- Permission rationale sheets (S28)
- Key change warning (S29)
- Find someone / search (S31)
- First contact — is this the right person? (S32)
- Report abuse (S33)
- Contacts / local address book (S34)

Back navigation always returns to the previous screen, never exits the app from a
conversation or call. The Android system back gesture works as expected.

---

## 3. Visual design system

### 3.1 Colour palette

Both light and dark themes are supported and follow the system setting. Exact tokens
should be implemented once and reused in every screen.

| Token | Light theme | Dark theme | Use |
|---|---|---|---|
| `bg` | `#F7F4EA` | `#0E1713` | App background |
| `surface` | `#FFFFFF` | `#16241D` | Cards, input bars, sheets |
| `surface_alt` | `#EFE8D8` | `#1E3027` | Secondary cards, own message bubble |
| `text` | `#1B2A22` | `#F3F0E6` | Primary text |
| `text_muted` | `#56655C` | `#A8B8AE` | Timestamps, hints, secondary text |
| `primary` | `#2F6B4F` | `#8FD3A8` | Primary buttons, active tab, own bubble accent |
| `on_primary` | `#FFFFFF` | `#0E1713` | Text/icons on primary |
| `accent` | `#B87628` | `#E8B86D` | Mascot details, highlights, badges |
| `secure` | `#2F7D57` | `#8FD3A8` | Verified badge, encryption lock, delivered |
| `warning` | `#9A6216` | `#F0C36A` | Key changed, offline, caution |
| `danger` | `#B83B32` | `#F08A7A` | Decline call, delete, block |
| `divider` | `#E2D9C7` | `#2A3E33` | Hairlines, separators |
| `bubble_other` | `#FFFFFF` | `#1E3027` | Received message bubble |
| `bubble_own` | `#DCEFE2` | `#244C3A` | Sent message bubble |

**Rules**

- Body text contrast must be at least 4.5:1; large text and icons at least 3:1.
- Never use colour alone to signal state: pair it with an icon and/or text.
- Avoid pure black and pure white in illustrations; use the warm ink and cream tones.
- Green is for secure/verified/delivered, gold/acorn for warmth and highlights, coral
  red only for destructive or decline actions.

### 3.2 Typography

Use the Android system sans-serif (Roboto) for all UI copy. No decorative body font:
it keeps the app small, readable and accessible, and avoids font-licence issues.
A custom rounded wordmark may be used for the logo only.

| Role | Size | Weight | Line height |
|---|---|---|---|
| Screen title | 26–28sp | SemiBold | 1.2 |
| Section heading | 18–20sp | SemiBold | 1.25 |
| Body | 16sp | Regular | 1.4 |
| Message text | 16sp | Regular | 1.35 |
| Button | 16sp | Medium | 1.2 |
| Caption / metadata | 12–13sp | Regular | 1.3 |
| Call timer / recording timer | 20–28sp | Medium, tabular numerals | 1.1 |

- Body text never drops below 14sp.
- Support Android font scaling up to 200% without clipping.
- Message bubbles and buttons wrap; never truncate an action label.
- Use tabular numerals for timers, durations and safety numbers.

### 3.3 Shape, spacing and elevation

- 8dp spacing grid; common gaps 8, 12, 16, 24, 32dp.
- Corner radii: buttons and pills 24dp; cards 18dp; bottom sheets 24dp top corners;
  message bubbles 18dp with a 4dp corner nearest the sender; avatars circular.
- Input fields: 16dp radius, 1dp `divider` border, 2dp `primary` border when focused.
- Elevation: subtle only. Cards use 1dp border or a soft shadow; no heavy drop shadows.
- Dividers are hairlines; avoid boxes inside boxes.

### 3.4 Iconography

- 24dp grid, 2dp rounded stroke, rounded caps and joins. Filled variants for active
  navigation tabs and selected states.
- Every icon has a text label or an accessibility label; never an unlabelled icon-only
  destructive action without a confirmation dialog.
- Friendly custom details are welcome on a few hero icons (chat, mic, lock), but the
  set must read clearly at 20dp.

### 3.5 Mascot and illustration style

- **Mascot:** a small, calm squirrel with a soft curled tail, acorn-brown fur, cream
  belly and a tiny leaf-green scarf or collar carrying a small brass key or acorn lock.
  Friendly round shapes, dot eyes, simple line mouth, no exaggerated teeth or weapons.
- **Style:** flat vector, 2–3 base colours plus one accent, gentle organic shapes,
  minimal texture, no gradients or 3D. Think modern picture-book, not corporate
  clip-art and not a cartoon mascot for children.
- **Use:** welcome, empty states, security explainer, permission rationales, calls on
  hold, delete/wipe confirmation and offline state. Do not place the mascot on every
  screen; it should feel like a helpful companion, not wallpaper.
- **Motion:** small, gentle animations only — a tail flick when a message is sent, an
  acorn lock clicking shut on send, a soft pulse while a call rings or a voice note
  records. Respect "remove animations" and reduced-motion settings.

### 3.6 Motion

- Standard transitions 150–250ms, ease-out.
- Sending: bubble settles in with a tiny lock/acorn confirmation.
- Incoming message: gentle slide-up, no bouncing.
- Voice memo: waveform bars rise while recording, pulse softly while playing.
- Calls: slow ring pulse around the avatar, never flashing.
- Never animate security-critical warnings; they appear immediately and stay until
  acknowledged.

---

## 4. Screen specifications

Each screen lists its purpose, layout, interactions and important states. All screens
use the shared theme and safe-area insets.

---

### S01 — Splash and launch

**Purpose:** instant calm and confirmation that the app is opening securely.

**Layout**
- Centred mascot head/lock mark on `bg`.
- Wordmark "Secret Squirrel" below in the display style.
- No advertising or spinner unless an operation is genuinely loading.

**Behaviour**
- Shown only while the process starts.
- If app lock is enabled, moves directly to S06 (unlock).
- Otherwise goes to S07 (Chats), or S02 on first launch.

---

### S02 — Welcome / onboarding

**Purpose:** explain the promise in one screen and start identity creation.

**Layout (top to bottom)**
1. Full-width friendly illustration: Shadow the squirrel holding a sealed envelope
   with a little brass acorn lock, sitting on a log or leaf.
2. Headline: "Private chats, calls and voice notes."
3. Three short proof points with small icons:
   - "No phone or email needed. No contact upload."
   - "Just a unique #handle like #pinkelephant."
   - "End-to-end encrypted. Nothing kept on our servers."
4. Primary button: "Get started".
5. Secondary text button: "I have an invite" (opens S09 scanner or paste-link sheet).
6. Small link: "How it works" (opens S23).
7. Footer note: "No account recovery or cloud backup. If you lose this phone, your
   chats are gone. Secret Squirrel is free of ads and trackers."

**States**
- First launch only. Returning users skip to unlock or Chats.

---

### S03 — Create identity: name, handle and avatar

**Purpose:** create the local identity with no phone number, no email and no fuss.

**Layout**
1. Progress indicator: "Step 1 of 2".
2. Heading: "Choose your Secret Squirrel identity".
3. Avatar preview circle (the delivered mascot avatar set, starting with a random
   pick) with a "Choose avatar" button underneath.
4. Display name field with placeholder "Name or nickname (optional)".
   Helper text: "People you message will see this. It does not have to be your real
   name, and you can change it later."
5. **Your handle card** (prominent, `surface` card):
   - Label: "Your handle".
   - Large, friendly text: `#pinkelephant` (two random words, generated by the app).
   - Helper: "This is how people find and add you. Handles are unique; your display
     name can be anything."
   - Secondary button: "Give me another" (rerolls the two-word handle before it is
     committed; a short numeric suffix is added automatically if the pair is taken,
     e.g. `#pinkelephant47`).
   - Small note if a suffix was added: "That pair was already taken, so we added a
     number."
6. Primary button: "Continue".
7. Text button: "Skip name for now" (keeps the generated handle; the display name can
   be set later in Edit profile).
8. Small local-only reminder: "This phone is your account. There is no recovery if you
   lose it — you can save a copy of anything you want to keep later."

**Interactions**
- Tapping the avatar opens a bottom sheet with the avatar choices (squirrels, acorns,
  leaves, simple forest badges) and a colour background choice.
- Display name can be blank; contacts then see the `#handle` only. Display names are
  not unique and are blocked from strings such as "Secret Squirrel", "admin" and
  "support".
- The handle is confirmed once when Continue is tapped; after creation it is permanent
  in v1 because links and QR codes depend on it.
- No phone-number or email field appears in onboarding; phone/email are optional in
  Edit profile later.

**Avatar sheet**
- Grid of round avatars, selected one has a green ring and check.
- No photo upload required; optional camera/gallery upload is deferred to a later
  version.

---

### S04 — App lock setup

**Purpose:** protect the app before any conversation exists.

**Layout**
1. Progress indicator: "Step 2 of 2".
2. Illustration: squirrel sitting beside a closed acorn-shaped padlock.
3. Heading: "Lock Secret Squirrel".
4. Body: "Use your fingerprint, face or a PIN so nobody else can open your chats."
5. Primary button: "Use fingerprint or face" (shown only if biometrics are available).
6. Secondary button: "Set a 6-digit PIN".
7. Text button: "Not now" with helper text: "You can turn this on later in Settings.
   Messages on this phone are still encrypted at rest."

**PIN entry sub-screen**
- Six large dots, numeric keypad, "Delete" and "Continue".
- Confirm PIN on a second screen; mismatch shows a gentle inline message and clears.
- No PIN hint or recovery question; explain: "If you forget your PIN you will need to
  reset the app and lose local history."
- Optional toggle: "Lock when I leave the app" (default on once a lock is set).

---

### S05 — Local-only notice (no recovery)

**Purpose:** make the local-only rule unmistakable with one tap and no fuss. Shown
once after app lock setup, before the first Chats screen.

**Layout**
1. Illustration: Shadow sitting beside an acorn box sitting on a phone/leaf.
2. Heading: "This phone is your account."
3. Body: "Secret Squirrel caches your messages, media and identity on this phone only.
   There is no account recovery, cloud backup or restore. If you clear Secret
   Squirrel's storage in Android settings, uninstall the app, or lose/reset
   this phone, your #handle and chat history are gone."
4. Small card: "Want to keep something? You can save a copy of chats, photos, voice
   notes or contacts from Settings whenever you choose."
5. Primary button: "Start chatting" (opens S07).
6. Small link: "How saving a copy works" (opens S26).

**States**
- One tap through; no form, no recovery kit, no restore option.
- Not shown again after it is completed (unless the app is reset).

---

### S06 — Unlock / app lock

**Purpose:** unlock the local database before any content is shown.

**Layout**
1. Mascot mark and "Secret Squirrel" wordmark.
2. Heading: "Welcome back" (or blank if no local profile name).
3. Six PIN dots.
4. Numeric keypad with large 48dp+ keys.
5. Biometric button (fingerprint/face) if enrolled and enabled.
6. Small link: "Use biometrics" / "Use PIN".

**States**
- Wrong PIN: dots shake once, message "That PIN did not match. Try again."
- After five failed attempts: 30-second cooldown timer; no data wipe by default.
- Biometric cancelled: stay on PIN screen; no error tone.
- If the app returns from background and the lock timeout has passed, show S06 before
  revealing any previous screen.

---

### S07 — Chats (home)

**Purpose:** the conversation list — the main screen of the app.

**Layout — top bar**
- Left: small squirrel mark + "Chats" title.
- Right: search icon (opens S31 Find someone); overflow not needed because Settings is
  a tab.

**Empty state**
- Centred illustration: Pip curled in a leafy nest beside a small closed mailbox.
- Heading: "Quiet in here."
- Body: "Find someone by #handle, name, phone or email, or share your code. Phone,
  email and contacts are optional; Secret Squirrel never uploads your contact list."
- Primary button: "Find someone" (opens S31).
- Secondary button: "Share my code" (opens S08).
- Text link: "Scan a code" (opens S09).

**Populated list**
Each row is at least 72dp tall:
- Circular avatar on the left, with a small online dot only if presence is enabled
  (default off).
- Display name in 16sp SemiBold (or the `#handle` when no display name is set).
- Preview line:
  - text message snippet;
  - "Photo" with tiny photo icon;
  - "Voice note · 0:12" with tiny microphone icon;
  - "File · contract.pdf" with tiny document icon;
  - "Voice call · 2:14" after a local call;
  - "Disappearing messages on" system line when relevant.
- Right side: time of last activity in 12sp muted text; unread count badge in
  `primary`/`accent`; small lock icon if the chat is verified.
- Divider inset from the left edge.

**Interactions**
- Tap a row opens S10.
- Long-press a row: bottom sheet with "Mark as read", "Mute", "Delete conversation"
  (confirmation; explains local copy only, contact keeps their copy).
- The `#handle` is shown in search results, the first-contact screen (S32), the
  conversation header/contact details (S20) and Edit profile (S25); the Chats list
  itself stays uncluttered.
- Pull-to-refresh is not needed: relay delivers pushes/live updates. Do not show a
  spinner just to look busy.

**States**
- Offline: slim banner under the top bar: "Waiting for connection. Messages will send
  when you're back."
- No permissions requested on this screen.

---

### S08 — Invite / My code

**Purpose:** share your handle/QR or find someone without needing anyone's phone
number or contacts.

**Layout**
1. Top app bar: "Invite".
2. Large card at the top:
   - Heading: "Share your code".
   - Large QR code in a cream card with rounded corners and a small squirrel mark in
     the centre. The QR encodes your `#handle` plus your identity key fingerprint.
   - Your handle underneath in large, readable text, e.g. `#pinkelephant`, with a small
     copy icon.
   - Buttons: "Share invite" (Android share sheet; may use the optional saved email),
     "Copy handle", "Show QR bigger".
3. Second card:
   - Heading: "Find someone".
   - Search field/button: "Name, #handle, phone or email" (opens S31).
   - Body: "Search by exact #handle, phone or email; try a name if they turned on name
     discovery; scan their code; or paste an invite link."
   - Primary button: "Find someone" (opens S31).
   - Secondary buttons: "Scan a code" (opens S09), "Paste invite link".
4. Privacy note at the bottom: "Your #handle is unique and permanent in v1. There is
   no account recovery. Your display name can be anything; people should verify your
   safety number before sharing anything private."

**States**
- Share sheet cancelled: stay on screen.
- Invalid or expired pasted link: inline message "That invite is no longer valid. Ask
  them to share a new code."
- If a scanned or pasted code carries a handle that does not match its key
  fingerprint: red warning "This code could not be verified" and do not continue.

---

### S09 — QR scanner

**Purpose:** scan a contact's invite or safety code.

**Layout**
1. Top bar: "Scan code" with close X.
2. Full-bleed camera preview (dimmed outside a large rounded square cut-out).
3. Inside the cut-out: four corner brackets in `accent`; subtle animated scan line.
4. Helper text under the viewfinder: "Point at the code".
5. Bottom row: "Choose from gallery" (if supported) and "Paste link".
6. Permission rationale if camera permission has not been granted (S28camera).

**States**
- Valid code: opens S32 First contact confirmation showing the scanned handle, display
  name and fingerprint before any chat is created.
- Invalid code: gentle message "That does not look like a Secret Squirrel code."
- Own code scanned: "That is your own code. Ask someone else to share theirs."
- Already a contact: "You already have a chat with Alex."
- Blocked contact: "This contact is blocked. Unblock them in Settings first."
- Fingerprint mismatch: "This code could not be verified. Do not continue."

---

### S10 — Conversation / chat

**Purpose:** read and send messages, photos, files and voice notes with one person.

**Top bar**
- Back arrow.
- Circular avatar + display name.
- Small verification badge beside the name:
  - verified: green shield with tick;
  - unverified: muted outline shield with tiny question mark;
  - key changed: warning triangle/acorn (opens S19/S29).
- Right actions: voice call button, video call button, overflow menu (three dots).
- Subtitle line only when relevant: "Encrypted" with tiny lock; or "Waiting for
  connection" while offline.

**Overflow menu**
- "Verify safety number"
- "Disappearing messages" (shows current timer, e.g. "Off" or "1 day")
- "Mute notifications"
- "Report abuse" (opens S33 — collects this phone's conversation with the contact for
  review, blocks them and records/restricts their IP)
- "Delete conversation"
- "Block and delete" (local block on this phone; nothing is sent to Secret Squirrel)

**Message area**
- Background `bg` with a very subtle optional leaf/acorn pattern at 3–5% opacity
  (disable in high-contrast mode).
- Date chips centred: "Today", "Yesterday", "12 December 2026".
- Incoming bubbles: left aligned, `bubble_other`, 18dp radius, 4dp top-left corner,
  dark text. Sender name not shown in 1:1 chat.
- Outgoing bubbles: right aligned, `bubble_own`, 4dp top-right corner.
- Bubble content types:
  1. **Text:** 16sp, wraps, preserves line breaks. Long URLs tappable after a safety
     confirmation? Keep URLs plain text in v1 unless approved; no automatic link preview
     (prevents leaks to third-party preview services).
  2. **Photo:** rounded image thumbnail (max 240dp wide) with a small photo icon in the
     corner; tap opens S15. Caption may appear below.
  3. **File:** document icon in a coloured rounded square, filename (max two lines),
     size, file type; tap opens S16.
  4. **Voice note:** play/pause circular button, animated waveform bars, duration
     (`0:12`), playback progress line and speed label on long-press (1x/1.5x/2x).
     Tapping play starts audio through the earpiece/speaker according to proximity.
     The bubble shows a small microphone icon and a lock badge.
- Bubble footer: timestamp (12sp muted) + delivery state icons:
  - clock: sending;
  - tick: sent to relay;
  - double tick: delivered to device;
  - double tick in `secure`: read (only if receipts enabled).
- System notices as centred small muted text or slim cards: "Safety number verified",
  "Messages disappear after 24 hours", "You blocked this contact", "Messages are
  waiting for connection".
- Key-changed banner directly under the top bar, persistent until acknowledged:
  amber card with warning icon, "Alex's security code changed. Review before sending."
  and a "Review" button opening S19.
- Unread/new message divider "New messages" when scrolled back.
- Tapping a photo/voice note while another voice note plays stops the previous one.

**Composer bar (fixed above keyboard)**
- Left icon button: plus/paperclip (opens an attachment sheet).
- Rounded pill text field: placeholder "Message"; expands up to five lines; emoji
  keyboard comes from the system IME.
- Inside or beside the pill:
  - Camera icon button (opens S13).
  - Microphone icon button (opens voice recorder S11). When the text field is empty,
    the microphone is the prominent action; when text is typed, the send button
    replaces it with a paper-plane/acorn-send icon.
- Attachment sheet (bottom sheet):
  - "Camera" (S13)
  - "Photo or file" (S14, system picker)
  - "Voice note" (S11)
  - "Location" is not included in v1 (privacy).

**Interactions and states**
- Long-press a bubble: bottom sheet with "Copy" (text), "Save" (photo/file/voice
  note — explicit user action), "Delete for me" and "Message info" (sent/delivered/read
  timestamps, file size, encryption status). "Delete for everyone" is not promised in
  v1 unless the protocol supports it; if added later it must clearly state what the
  other side sees.
- Sending while offline: bubble shows clock and sits in queue; a slim banner says
  "Sending when you're back online." No error modal.
- Failed send: red retry chip inside the bubble: "Not sent · Retry".
- Conversation opened from a notification: highlight the relevant message briefly with
  a pale gold background.
- Blocked contact: composer replaced by a grey bar "You blocked this contact" with an
  "Unblock" link.
- Deleting the conversation: confirmation dialog "Delete this conversation from this
  phone? Your contact keeps their copy unless messages are set to disappear."

**Accessibility**
- Each message is announced with sender, type and state: "Voice note from Alex, 12
  seconds, delivered".
- Voice note controls have labels "Play voice note from Alex, 12 seconds" and "Pause".
- Waveform is decorative but playback progress has an accessible percentage.
- Composer controls are reachable in natural reading order: attachments, text field,
  camera, microphone/send.

---

### S11 — Voice memo recorder

**Purpose:** record a clear voice note and send it end-to-end encrypted. This is a
first-class feature, not hidden in a menu.

**Entry**
- Tap the microphone button in the composer (or "Voice note" in the attachment sheet).

**Permission**
- First use shows S28microphone rationale: "Secret Squirrel needs the microphone to
  record a voice note. The recording is encrypted on your phone before it is sent.
  Nothing is kept on our servers." Buttons: "Continue" / "Not now".
- System permission only after the user taps Continue. If permanently denied, show a
  card with "Open settings" and "Cancel".

**Recording state (composer transforms in place)**
- The composer becomes a rounded recording bar on `surface`:
  - Left: red/coral recording dot with a soft pulse, and elapsed time `0:07` in
    tabular numerals.
  - Centre: live waveform bars — rounded vertical bars in `accent`/`primary` that rise
    and fall with the microphone level. Keep 28–36 bars visible; no scrolling wave.
  - Right: a large round "Stop" button (square inside a circle) and a small trash
    button to cancel.
- Above the bar, a helper line: "Recording voice note · tap stop to review" or
  "Slide away from the microphone to cancel" if slide-to-cancel is implemented.
  Simpler v1: explicit Stop and Trash buttons; no hidden swipe gesture required.
- Timer cap: **5:00** maximum (configurable). At 4:30 the timer turns `warning` and a
  line appears "30 seconds left". At 5:00 recording stops automatically and opens the
  review state.

**Review state (after Stop)**
- The recording bar becomes a preview card:
  - Play/pause button for the recorded memo.
  - Waveform with seek/progress.
  - Duration and size, e.g. `0:18 · 142 KB`.
  - "Re-record" (trash/rotate icon) and "Send" (paper plane, primary).
  - Small link "Add caption" (optional text caption sent alongside the voice note).
- If the user presses back or the trash button: confirm "Discard voice note?" with
  "Discard" / "Keep recording".
- If a call arrives or the app goes to background while recording: stop recording,
  keep the preview draft for 10 minutes, and show a notification/hint to return.

**Playback in a message bubble**
- Circular play/pause button in `primary` with a small microphone glyph.
- Waveform bars fill with progress; remaining duration counts down on the right.
- Tapping the waveform seeks (accessible controls also expose 5-second skip).
- Speaker/earpiece toggle via the proximity sensor; a small speaker icon appears on the
  bubble while playing.
- Playing a second voice note stops the first.
- A small lock/acorn icon and the delivery ticks sit in the bubble footer.

**Privacy and storage**
- The temporary recording is written to app-private storage and encrypted before
  upload. The unencrypted temporary file is deleted after sending or discarding.
- No automatic transcription in v1. No server-side retention after delivery/expiry.
- Saving a received voice note to the phone is an explicit "Save" action in the
  message menu.

**Accessibility**
- Recording start/stop, elapsed time and remaining time are announced without reading
  every second aloud.
- Haptic tick when recording starts and stops.
- All controls are at least 48dp and labelled: "Start recording", "Stop recording",
  "Play recording", "Send voice note", "Discard".

---

### S12 — Voice note states (message lifecycle)

This is not a separate screen; it defines the states drawn inside S10/S11.

| State | Visual |
|---|---|
| Recording | Red dot + timer + live waveform + Trash + Stop |
| Recorded draft | Play/pause + waveform + duration/size + Re-record + Send |
| Uploading | Bubble with progress ring around play button, `Sending…` |
| Sent | Bubble with ticks; waveform static until played |
| Playing | Play button becomes pause; waveform fills with `primary`; small speaker icon |
| Paused | Waveform keeps filled portion; play button returns |
| Downloaded | Normal bubble; no download icon needed unless the attachment was deferred |
| Expired/disappeared | Bubble removed; optional subtle system line "Message disappeared" | 

---

### S13 — Camera and photo preview

**Purpose:** take a photo inside the app without handing it to a third-party camera or
gallery app.

**Camera screen**
- Full-screen viewfinder with rounded corners inset 12dp.
- Top bar over camera: close X on the left; flash toggle and flip-camera on the right.
- Bottom controls:
  - Gallery/profile thumbnail on the left (explicitly "Choose a photo" via system
    picker; no broad gallery permission).
  - Large round shutter button in the centre (white ring with cream inner circle).
  - Camera switch on the right.
- Small privacy caption above controls: "Photos are encrypted before sending."
- Permission rationale before first use (S28camera). No camera permission requested at
  install.

**Photo preview (S13b)**
- The captured photo fills the upper two-thirds on a dark surface.
- Bottom card:
  - Optional caption field "Add a caption".
  - Primary "Send" button.
  - Secondary "Retake" and a small "Edit" (crop/rotate) deferred to later.
- EXIF metadata (location, device, timestamp) is stripped by default before
  encryption; a small line says "Location and camera details removed."
- Tapping back asks "Discard this photo?" if a caption or edit was made; otherwise
  returns to chat.

---

### S14 — Attachment picker and preview

**Purpose:** choose a file from the phone and send it encrypted.

**Flow**
- Tapping "Photo or file" opens the Android system document picker
  (`ACTION_OPEN_DOCUMENT`). The app does not request broad storage permission.
- After selection, show a preview card inside the conversation:
  - File icon/thumbnail, filename (truncated to two lines), size and type.
  - Optional caption field.
  - Primary "Send"; text button "Remove".
  - For very large files: show "Large file · Wi-Fi recommended" and size warning if
    over the configured limit (e.g. 100 MB). Do not silently fail.
- Sending progress appears in the outgoing bubble as a rounded progress bar with
  percentage; cancel (X) aborts and deletes the temporary encrypted upload.

**States**
- Unsupported or unreadable file: "That file could not be opened. Choose another."
- Offline: file stays in the draft/outbox with "Waiting for connection".

---

### S15 — Photo / media viewer

**Purpose:** view a photo or image attachment at full screen.

**Layout**
- Full-screen dark `#08110D` background with the image fitted and pinch-to-zoom.
- Top bar overlay: back arrow; sender name and time; overflow menu.
- Bottom bar overlay: "Save" (explicit), "Share" (system share sheet, with a warning
  that sharing leaves the app's protection), and "Reply" deferred to later.
- Tap the image once to hide/show the bars; double-tap to zoom.
- Swipe down gently to dismiss when not zoomed.

**States**
- Image still downloading: blurred placeholder with a small circular progress and
  "Downloading encrypted photo…".
- Download failed: icon + "Could not load photo. Try again."
- Disappeared/expired: "This photo is no longer available."

---

### S16 — Document / file viewer card

**Purpose:** handle attachments without pretending the app can render every format.

**Layout**
- Full-screen or bottom sheet with a large file-type tile (PDF, DOC, XLS, ZIP, AUDIO,
  generic), filename, size, sender and time.
- Primary button: "Open" — hands off to the system default app via a content URI.
  First time, show a short note: "Opening with another app may keep a copy outside
  Secret Squirrel. Continue?"
- Secondary button: "Save to phone" (explicit; saves a decrypted copy where the user
  chooses).
- No in-app PDF/Office rendering in v1; keep the surface small and safe.

---

### S17 — Voice call

**Purpose:** encrypted 1:1 voice calls made app-to-app (peer-to-peer WebRTC) wherever
the network allows, with no recording and no server call record.

#### S17a Incoming call

- Full-screen over the lock screen or app (use a full-screen intent/notification with
  clear caller identity and privacy-respecting preview).
- Large circular avatar with a slow pulsing ring.
- Name or short ID; verified badge if known.
- Subtitle: small lock icon + "End-to-end encrypted · peer-to-peer".
- Two large round buttons at the bottom:
  - Decline (coral/red) with phone-down icon.
  - Accept (green) with phone icon.
- While ringing: subtle animation and optional gentle haptic; no loud loop by default.
- If the caller's key changed or they are unverified: a small amber note under the
  name, "Not verified yet" (do not block the call).
- Blocked contacts cannot ring this phone: the app rejects their call signalling
  locally and shows nothing. After a report, the relay also refuses their signalling.

#### S17b Outgoing / connecting

- Avatar, name, "Calling…" status, and a small encryption lock line.
- Cancel button at the bottom.
- If the user has blocked the contact, or the relay has blocked them after a report,
  the call cannot be placed: "You blocked this contact" / "This contact is blocked."
- If the relay cannot be reached: "Waiting for connection…" then after timeout
  "Could not place the call. Check your connection."

#### S17c Active call

- Background: `bg` with a soft radial glow or blurred avatar backdrop.
- Top: avatar, name, verified badge — persistent so the user always knows who they are
  talking to.
- Centre: elapsed call timer in large tabular numerals.
- Encryption strip: small lock icon + "End-to-end encrypted · peer-to-peer".
- Controls arranged in one row (or two rows on small screens), each with a label:
  - Mute / Unmute microphone
  - Speaker / Earpiece
  - Video (switches to S18)
  - Keypad (DTMF) — optional, shown only if needed for phone-system calls
  - End call (large coral/red button, separated visually)
- **No record button.** A small line in the overflow explains: "Calls are made
  app-to-app where your network allows and are never recorded by Secret Squirrel.
  The relay only helps connect the call."
- When the call ends: return to the conversation; a local system line may appear
  "Voice call · 02:14" stored only on this device.

#### States
- Bluetooth/headset connected: small headset icon beside the timer.
- Poor connection: amber dot with "Weak connection" (no nagging popup).
- Call failed/declined/busy: brief full-screen message or in-chat line, then return.
- Reconnecting: "Reconnecting…" under the timer; cancel remains available.

---

### S18 — Video call

**Purpose:** encrypted 1:1 video calls made app-to-app (peer-to-peer WebRTC) wherever
the network allows, with a clear privacy indicator.

**Layout**
- Full-screen remote video (or avatar placeholder while camera is off / connecting).
- Top overlay: back/minimise? No accidental minimise; show name and verified badge,
  encryption lock strip, and call timer.
- Self-view PiP in the top-right or bottom-right: small rounded rectangle (110×160dp)
  with a drag handle; tap to swap camera; mirror on front camera only.
- Bottom control row:
  - Mute microphone
  - Camera on/off (turns video off but keeps call)
  - Flip camera
  - Speaker
  - Switch to voice call
  - End call (red)
- Camera preview turns off when the user disables camera; show avatar placeholder in
  the remote view if their camera is off.
- Same encryption strip: "End-to-end encrypted · peer-to-peer video".
- No recording button or screenshot shortcut; `FLAG_SECURE` blocks capture. Blocked
  contacts cannot ring, and the relay helps connect the call but never records it.

**States**
- Camera/mic permission rationale before first call (S28).
- Low light or low bandwidth: show a small "Video quality reduced" note; keep call
  audio working.
- Incoming video call: same as S17a but with a video-camera icon and "wants to video
  call" line.
- Reconnecting / ended states mirror S17.

---

### S19 — Safety number / verify contact

**Purpose:** let two people confirm they are talking to the right person.

**Layout**
1. Top bar: "Verify contact" with back arrow. Reached from S32 First contact, S20
   contact details, or the conversation overflow menu.
2. Contact card: avatar, display name, `#handle` with copy icon, and a verification
   status pill.
3. Large monochrome QR code inside a cream card (scannable by the other person).
4. Heading: "Safety number".
5. 60-digit number in six blocks of ten digits (or twelve groups of five), large and
   tabular, e.g. `12345 67890  ...`. Easy to read aloud.
6. Actions: "Copy number", "Scan their code" (opens S09 in verify mode).
7. Explanation card: "Compare this number with Alex in person or over a channel you
   already trust. If it matches, you are talking to the right person. A display name
   alone is not proof of who someone is."
8. Status card:
   - Unverified: "Not verified yet" with primary button "Mark as verified".
   - Verified: green shield with tick, "Verified on 21 December 2026" and a text
     button "Remove verification", plus "Verified" appears beside the contact's
     display name everywhere.

**States**
- Key changed: amber/red banner at the top: "Their security code changed. Verify
  again before sharing anything private." The old verification is cleared
  automatically.
- Copy confirmation: toast "Safety number copied".

---

### S20 — Contact / chat settings

**Purpose:** controls for one conversation.

**Layout**
1. Top bar: "Contact" with back arrow.
2. Contact header: large avatar, display name, `#handle` with copy icon, verification
   status pill.
3. Quick actions row: "Voice call", "Video call", "Verify".
4. Settings list:
   - **Disappearing messages** — current value ("Off", "1 hour", "1 day", "7 days"),
     chevron to S21.
   - **Mute notifications** — switch.
   - **Message notifications preview** — "Show sender only" / "Hide content".
   - **Report abuse** — opens S33 (collects the conversation on this phone with this
     contact for review, blocks them from contacting you again and records/restricts
     their IP address).
   - **Block contact** — local block on this phone; confirmation explains they cannot
     message or call you and you will not see each other's updates. Nothing is sent to
     Secret Squirrel.
   - **Delete conversation** — destructive row; confirmation explains local copy only.
5. Footer: "Blocking stays on your phone. Only a report sends your conversation for
   review and triggers a server-side block and IP restriction. Your local contact list
   never leaves this phone."

---

### S21 — Disappearing messages selector

**Purpose:** choose a timer for one conversation.

**Layout (bottom sheet)**
- Grab handle, title "Disappearing messages".
- Explanation: "New messages will disappear from both phones after the time you
  choose. The server never keeps a copy."
- Radio list:
  - Off
  - 1 hour
  - 1 day (default suggestion)
  - 7 days
  - Custom… (future; hidden in v1)
- Note: "Both people see that disappearing messages are on. Existing messages are not
  affected."
- Primary button: "Save".

**States**
- Changing the timer posts a small system line in the conversation: "Disappearing
  messages set to 1 day."
- If the timer is changed by the other side, show the same system line with their name.

---

### S22 — Settings (tab)

**Purpose:** one calm place for identity, privacy, security and help.

**Layout**
- Top title "Settings".
- Profile card at top: avatar, display name, `#handle` with copy button, "Edit profile"
  chevron (S25).
- Section **Privacy & security**:
  - **App lock** — "On · Fingerprint" or "Off"; taps to S04-style setup/manage screen.
  - **Screen capture protection** — switch (default on; turning off warns that
    screenshots and recent-app previews may expose content).
  - **Discoverable by name** — switch (default off). Helper: "Let people find you by
    searching your display name. If off, people can still find you with your exact
    #handle, phone, email or QR code. Searches are not logged."
  - **Discoverable by phone** — switch (default off; shown only when a phone number is
    saved in Edit profile). Helper: "Let people find you by exact phone number. Off by
    default. Only a keyed lookup is sent; your number is never shown in results."
  - **Discoverable by email** — switch (default off; shown only when an email is saved
    in Edit profile). Helper: "Let people find you by exact email address. Off by
    default. Your email is never shown in results."
  - **Default disappearing messages** — current value; taps to a selector like S21
    (applies to new conversations only).
  - Notifications are content-free and never show message previews (the old preview
    selector was removed in 0.4.9).
  - **Blocked contacts** — count and chevron to S24.
  - **Read receipts** — switch (default off; explanation: turning on lets contacts know
    when you read their messages).
- Section **Chats & media**:
  - Auto-download media was removed in 0.4.9 until attachment download is connected.
  - **Voice note length** — informational only ("Up to 5 minutes per note").
  - **Contacts** — "Saved contacts · N" chevron to S34 (local address book).
  - **Save a copy** — opens S26. Subtitle: "Save chats, media or contacts yourself".
  - **Storage** — shows encrypted local vault and media storage used.
    Note: "Messages are stored encrypted on this phone only. Clearing Secret Squirrel's
    storage in Android settings deletes your chat history and identity — there is no
    server copy."
- Section **About**:
  - **How Secret Squirrel protects you** — opens S23.
  - **Privacy policy**, **Terms**, **Open-source licences / security policy**.
  - **App version** — `0.1.0` etc.
- Section **Danger zone** (visually separated):
  - **Delete identity and local history** — red row; opens S27.

**States**
- No account server to sign out of; no "logout" wording. Use "Delete identity" or
  "Reset app".
- There is no backup, restore or recovery row anywhere in Settings; Settings must
  never imply that a lost identity can be recovered.
- If notifications are blocked at system level, show a small inline card under the
  Settings header with "Notifications are off in Android settings · Open settings".

---

### S23 — Security explainer ("How Secret Squirrel protects you")

**Purpose:** friendly, accurate transparency page for everyone.

**Layout**
- Illustrations with short sections, scrollable, generous spacing:
  1. **Locked on your phone** — "Your messages, photos and voice notes are encrypted
     on your device before they are sent. Your local history is encrypted at rest."
  2. **Only you and your contact have the key** — "Secret Squirrel does not hold the
     keys needed to read your messages or listen to your calls."
  3. **We do not keep a copy** — "The relay holds an encrypted message only until it
     is delivered or its short expiry passes, then deletes it. There is no server-side
     chat history, no contact upload and no advertising profile."
  4. **No recovery or cloud backup** — "Your identity and messages are cached encrypted
     on this phone only. If you clear Secret Squirrel's storage in Android
     settings, uninstall the app, or lose/reset the phone, your chats are gone; we
     cannot reset or restore them. You can save your own copy of chats, media or
     contacts from Settings — saved files are no longer protected by Secret Squirrel."
  5. **Optional phone and email** — "No phone number or email is needed. If you add
     them in Edit profile they stay encrypted on this phone; the directory stores only
     a keyed lookup value and only when you turn on discovery, which is off by
     default."
  6. **Reporting abuse** — "We do not record chats. If you report someone, your app
     collects the conversation you have with them on this phone — messages, media and
     call events still stored — and sends it for review. Sending the report blocks
     them from messaging or calling you again and records and restricts their IP
     address. Blocking without a report stays on your phone. We do not scan chats."
  7. **Calls and voice notes** — "Voice notes are encrypted like messages. Calls are
     made app-to-app where your network allows, end-to-end encrypted, and never
     recorded by Secret Squirrel; the relay only helps connect them."
  8. **What encryption does not hide** — honest limitation: "Like any messenger,
     encrypted content does not hide basic connection metadata such as when you are
     online or the IP address used to connect. We keep that data to the minimum
     needed to deliver messages. A reported account's IP is recorded only with a
     report and used for the block restriction."
  9. **Verify who you are talking to** — explain safety numbers in one sentence.
- Footer links: full security and privacy documentation.
- Mascot illustration at the top or bottom: squirrel wrapping a ribbon around an acorn
  lock.

---

### S24 — Blocked contacts

**Purpose:** review and unblock people.

**Layout**
- Top bar: "Blocked contacts".
- Empty state: small illustration, "No blocked contacts", body "When you block someone
  they cannot message or call you."
- Populated list: avatar, display name and `#handle`, "Unblock" text button on each
  row.
- Unblocking shows a confirmation "Unblock Alex? They may be able to message you again."
- Note at the bottom: "Blocking is local to this phone. To report abuse and trigger a
  server-side block and IP restriction, use Report abuse in the conversation before
  unblocking."

---

### S25 — Edit profile

**Purpose:** change how contacts see you and optionally add contact details.

**Layout**
- Top bar: "Edit profile", back arrow.
- Large avatar with "Change avatar" button (opens avatar sheet as S03).
- Display name field, placeholder "Name or nickname (optional)", helper "People you
  message see this. It does not have to be your real name and you can change it at any
  time. Display names are not unique."
- `#handle` row (read-only) with copy button. Example `#pinkelephant`. Explanation:
  "Your handle is your permanent account address in v1. Share it or your QR code so
  people can find you."
- **Phone number (optional)** field, placeholder "+61 400 000 000". Helper: "Not used
  for login or recovery. Searchable only if you turn on Discoverable by phone in
  Settings. Remove any time." If saved, show a "Remove" text button.
- **Email address (optional)** field, placeholder "you@example.com". Helper: "Used
  when you share an invite, or as a reply address for an abuse report. Searchable
  only if you turn on Discoverable by email. Not used for login or recovery." If
  saved, show a "Remove" text button.
- Small privacy note: "These details are never required. They stay encrypted on this
  phone; other people cannot see them unless you turn on the matching discovery
  switch." 
- Primary button: "Save".
- Secondary button: "Share my handle" (Android share sheet with `#handle` and invite
  link/QR; may prefill the saved email as the share target).

---

### S26 — Save a copy (export)

**Purpose:** let the user explicitly save their own copy of chats, media or contacts.
There is no backup, cloud restore or account recovery.

**Layout**
- Top bar: "Save a copy".
- Intro card: "Secret Squirrel has no cloud backup and no account recovery. Your
  messages are cached on this phone only. If you clear the app's storage,
  uninstall it, or lose/reset the phone, your chats are gone. You can save your own
  copy to a file whenever you like."
- Export options (cards/rows):
  - **Chat history** — "Save text messages as a readable file."
  - **Photos and voice notes** — "Save original media to a folder you choose."
  - **Contacts** — "Save your saved contacts as a CSV or vCard file."
- Each option uses the Android system file picker and asks for app-lock verification
  if app lock is on.
- Warning card: "Saved copies are not protected by Secret Squirrel's end-to-end
  encryption. Anyone who gets the file can read it. Keep it private."
- Footer note: "There is no restore or import in v1. Keep this phone if you want to
  keep your #handle."

**States**
- File picker cancelled: stay on screen.
- Export success: toast "Saved. Keep it private."
- Export failure: inline message with a Try again action; never leaves a partial file.
- Uses the system file picker; no broad storage permission.

---

### S27 — Delete identity and local history

**Purpose:** an explicit, honest exit.

**Layout**
- Top bar: "Delete identity".
- Warning illustration: mascot closing an empty acorn box.
- Heading: "Delete everything on this phone?"
- Body: "This erases your identity, keys, messages, photos, voice notes, files and
  settings from this phone. Secret Squirrel has no backup, no recovery and no server
  copy. Your contacts will not be able to reach this identity again, and the #handle
  cannot be reclaimed."
- Checkbox: "I understand this cannot be undone" (disabled primary button until
  ticked).
- Danger primary button: "Delete identity and history".
- Secondary button: "Cancel".
- Optionally offer a "Save a copy first" link (S26) before deleting.

**States**
- Requires app lock/biometric confirmation.
- Deleting shows a brief progress indicator and then returns to S02 Welcome.

---

### S28 — Permission rationale sheets

The app asks for permissions only in context, never at launch. Each rationale is a
rounded bottom sheet with an illustration, one short explanation, one primary button
and "Not now".

#### S28 camera
- Illustration: squirrel holding a small camera with a leaf over the lens.
- Title: "Allow the camera?"
- Body: "Secret Squirrel uses the camera only when you take a photo to send. Photos
  are encrypted on your phone before they leave it."
- Buttons: "Continue" / "Not now".
- If permanently denied: card with "Open Android settings".

#### S28 microphone
- Illustration: squirrel speaking into a tiny acorn microphone.
- Title: "Allow the microphone?"
- Body: "Secret Squirrel uses the microphone for voice notes and calls. Voice notes
  are encrypted before they are sent and never stored on our servers."
- Buttons: "Continue" / "Not now".

#### S28 notifications
- Illustration: squirrel beside a little lantern/bell.
- Title: "Turn on notifications?"
- Body: "Get a quiet alert when someone you trust messages or calls. By default,
  previews show only the sender's name, not the message."
- Buttons: "Turn on" / "Not now".

---

### S29 — Key change warning

**Purpose:** clearly warn that a contact's encryption key changed.

**Layout**
- Inline amber banner at the top of S10 (not a blocking modal) with warning icon,
  text and "Review" button.
- Tapping Review opens S19 with a warning card at the top and the verification
  controls.
- If the user sends anyway, keep a small amber "Unverified" badge next to the contact
  name until verification is completed.
- Copy: "Alex's security code changed. This can happen if they reinstalled Secret
  Squirrel or changed phones. Verify the new code before sharing anything private."

---

### S30 — Offline, loading, and error states

**Global rules**
- Never show a blocking spinner for normal navigation; screens render from encrypted
  local storage.
- Offline banner: slim card under the top bar with a small cloud-off/leaf icon:
  "Waiting for connection. Messages will send when you're back."
- Reconnect: banner disappears with a brief "Connected" pill for 2 seconds.
- Relay error while sending: message bubble shows "Not sent · Retry"; no modal.
- Server maintenance/unreachable on first send: friendly card "Secret Squirrel is
  having trouble reaching the relay. Your message is saved on this phone."
- Empty lists get a mascot illustration and one clear action.
- Every error includes a next step; never show raw HTTP codes or stack traces.

---

### S31 — Find someone / search

**Purpose:** find a person by exact `#handle`, phone or email, or by display name
when that person has chosen to be discoverable.

**Entry:** search icon on Chats (S07); "Find someone" on Invite (S08); the compose
button on Chats; "Find someone" in Contacts (S34).

**Layout**
1. Top bar: "Find someone" with back arrow.
2. Search field: magnifier icon, placeholder "Name, #handle, phone or email", clear X.
3. Helper line under the field: "Exact #handle, phone or email always works. Name
   search only shows people who turned on name discovery."
4. Initial/empty state: small illustration of a squirrel with a magnifying glass;
   body "Names are not unique. Check the #handle and verify the safety number before
   sharing anything private."; text button "Scan their QR code" (opens S09).
5. Results list (after typing two or more characters):
   - Each row: avatar, display name (or `#handle` when no name is set), `#handle` in
     13sp muted text, verified/unverified pill, and a "Message" action.
   - Exact `#handle`, phone or email matches appear first, labelled "Exact handle" or
     "Exact match". The matched phone/email is never displayed in the result.
   - Name matches appear below; several people may share a name, so handles are
     always shown clearly.
   - A small note above name results: "Names can be the same. Check the #handle and
     verify before sharing private information."
6. Footer note: "Your searches are not saved on our servers."

**Behaviour and states**
- Input beginning with `#` (or a bare handle) triggers an exact handle lookup.
  Leading `#` is optional; matching is case-insensitive and displays lowercase.
- Input containing `@` triggers an exact email lookup only against people who enabled
  **Discoverable by email**.
- Input that looks like a phone number (digits, spaces, `+`, `-`) triggers an exact
  phone lookup only against people who enabled **Discoverable by phone**.
- Any other input triggers display-name search only across users who enabled
  **Discoverable by name**.
- Minimum two characters for name search; short debounce; no server-side search
  history.
- No result: "No one found. Check the #handle, or ask them to share their QR code."
  If a name/phone/email search returns nothing: "No discoverable person matched. They
  may have discovery off — search their exact #handle instead."
- Rate limited: "Too many searches. Try again in a minute."
- Invalid handle characters: inline hint "Handles use lowercase letters and numbers."
- Tapping a result or "Message" opens S32 First contact confirmation, never directly
  into a chat.
- Offline: "Search needs a connection. You can still scan a QR code or paste an invite
  link." Message sending queue is unaffected.
- Accessibility: results announce display name, handle and verification state; the
  search field has a clear label; handles are read with a short pause after the `#`.

---

### S32 — First contact: is this the right person?

**Purpose:** pause before opening a new conversation and make the user confirm the
handle and, ideally, the safety number.

**Entry:** selecting a result in S31, scanning a code in S09, or opening a pasted
invite link.

**Layout**
1. Top bar: "New contact" with back/close X.
2. Large circular avatar of the person.
3. Display name in 22sp SemiBold (or `#handle` when no name is set).
4. `#handle` in large, clear text with copy icon, e.g. `#pinkelephant`.
5. Status pill: "Not verified yet" (amber/muted outline), or "Code scanned" when the
   person was found via QR.
6. Identity card: safety-number fingerprint preview in grouped blocks with a "View
   safety number" chevron (S19). If entered from a scanned QR, show "Code matches
   handle" or a warning if the fingerprint does not match.
7. Warning card (shield/lock icon): "Anyone can use any name. Check the #handle and
   verify the safety number before sharing anything private."
8. Action buttons:
   - Primary: "Start chat" (creates/opens S10 and adds the contact).
   - Secondary: "Verify safety number" (opens S19).
   - Secondary: "Scan their code" (opens S09 in verify mode; returns to S32).
   - Text: "Cancel".
9. When entered from a matched QR scan, the primary label may read "Start secure
   chat".

**States**
- Verified via S19: status pill becomes green "Verified" with shield tick; "Start
  chat" stays available.
- Fingerprint mismatch from a scanned code: warning card in `danger`; primary
  disabled; text "Do not continue unless you can verify the person another way";
  only "Cancel" is available.
- Already a contact: primary changes to "Open chat" with "Verify safety number" as
  the secondary action.
- Blocked contact: "This contact is blocked" with "Cancel" only.
- Cancel returns to the previous screen without creating a contact.
- No message can be sent until "Start chat" is tapped.

---

### S33 — Report abuse

**Purpose:** report a contact or conversation. Sending a report collects the
conversation the reporter has with that account on this phone for review, blocks the
account from contacting the reporter again, and records/restricts the reported
account's IP address. Normal chats are never recorded.

**Entry:** S10 overflow → "Report abuse"; S20 Contact settings → "Report abuse"; or
from a contact's profile.

**Layout**
1. Top bar: "Report abuse" with close X.
2. Contact summary: avatar, display name, `#handle`.
3. Reason radio list:
   - Spam or scam
   - Harassment or threats
   - Impersonation
   - Illegal content
   - Other
4. Description field (optional): "Tell us what happened" (up to 1,000 characters).
5. **Conversation snapshot card:** "The conversation you have with Alex on this phone
   will be collected and sent for review." It lists what is included: messages,
   photos, voice notes, files and call events still present in this conversation on
   this phone. Note: "Anything you have deleted or that has disappeared is not
   included — Secret Squirrel has no server copy." Button: "Preview what will be
   sent" opens a read-only scrollable preview.
   Warning: "This conversation leaves end-to-end encryption and will be seen by
   moderators. It may include your own messages and personal details too."
6. **Block and IP restriction card:** "Sending this report will block `#handle` from
   messaging or calling you again. Secret Squirrel will record their IP address and
   restrict it as part of the report."
7. Reply email field (optional), prefilled from the saved profile email if present.
   Helper: "Only if you want an update on this report. Not used for login."
8. Checkbox: "I understand this conversation will be sent for review and this contact
   will be blocked" — required before the primary button enables.
9. Primary button: "Send report and block" (disabled until a reason is selected and the
   checkbox is ticked).
10. Secondary button: "Block without reporting" (blocks on this phone only; nothing is
    sent and no IP is recorded).

**States**
- Sending: the app blocks the contact locally immediately, then uploads the report
  snapshot. If upload fails: "Couldn't send the report. Alex is still blocked on this
  phone. Try again."
- Sent: confirmation "Report sent. Alex is blocked and can no longer message or call
  you. Their IP address was recorded and restricted." Go back to Chats.
- Block without reporting: "Blocked on this phone. No conversation was sent."
- Sent email reply: "If you gave an email, we may use it only to reply to this report."
- Rate limited: "You have sent several reports. Try again later."
- Server never scans chats automatically; the snapshot includes only the conversation
  the reporter still has on this phone with the reported account.
- Accessibility: the snapshot card announces counts of messages, photos, voice notes
  and call events; the preview is navigable item by item.

---

### S34 — Contacts (local address book)

**Purpose:** optional private address book stored only on this phone. No upload, no
automatic address-book sync and no permission to read the system contacts.

**Entry:** S22 Settings → "Contacts"; S07 Chats compose sheet → "Contacts"; S31
"Saved contacts" shortcut.

**Layout**
1. Top bar: "Contacts" with back arrow and search icon for filtering saved entries.
2. Info card: "Saved only on this phone and encrypted. Secret Squirrel never uploads
   your contact list. Add someone by #handle, phone number or email."
3. Saved contacts list (if any):
   - Row: avatar, saved name, `#handle` if known, optional small phone/email icon.
   - Tap opens the existing chat (S10) if one exists, otherwise S32 First contact.
   - Long-press: "Edit" / "Delete saved contact". Deleting a saved address does not
     delete the conversation unless the user also chooses that.
4. Primary button: "Add contact" opens a small form:
   - Name or nickname (optional).
   - `#handle` (optional).
   - Phone number (optional).
   - Email address (optional).
   - Helper: "At least one of #handle, phone or email is needed. You can use Find to
     look them up."
   - Primary: "Save"; secondary when phone/email is entered: "Find".
5. Text link: "Find someone" (opens S31).

**Behaviour and states**
- Saved contacts are local-only; at least one of `#handle`, phone or email is required.
- Tapping "Find" with a phone or email runs a single exact lookup in S31 against users
  who opted into phone/email discovery; only that single value is sent, hashed, and
  lookups are rate-limited. There is no bulk lookup.
- No `READ_CONTACTS` permission in v1; no automatic import from the system address
  book.
- Empty state: "No saved contacts yet. This is your private address book — nobody
  else can see it."
- Adding a saved contact is not verification; safety numbers still matter.

---

## 5. Key user flows

### 5.1 First launch
S01 Splash → S02 Welcome → S03 Name, #handle and avatar → S04 App lock → S05
Local-only notice → S07 Chats (empty). Onboarding is two short steps plus a one-tap
notice; there is no phone/email form, no recovery kit and no restore.

### 5.2 Connect with someone
**By handle, phone, email or name:** S07 Chats → search icon (S31 Find someone) →
type `#pinkelephant`, a phone number, an email or a display name → choose a result →
S32 First contact confirmation → verify if desired → Start chat → S10. Your `#handle`
and display name are shown. Exact handle search always works. Phone and email searches
match only people who turned on the matching discovery switch; name search only
matches people who turned on name discovery. The matched phone/email is never shown in
results.

**By QR or invite:** Person A: S08 Invite → "Share my code" (QR and handle). Person B:
S08 Invite → "Scan a code" → S09 Scanner → S32 First contact confirmation → Start chat
→ S10. Both see a system line "You are now connected. Verify each other's safety
number." A tap opens S19.

**From saved contacts (optional):** S34 Contacts → "Add contact" with a name and
optional #handle, phone or email → "Find" performs a single exact lookup and opens
S32. Nothing is uploaded in bulk.

### 5.3 Send a text message
S10 → type in composer → send button appears → tap send → bubble slides in with clock
state → tick → double tick; if offline, waiting banner and clock state.

### 5.4 Send a voice note
S10 → tap microphone → (first time: S28 microphone) → recording bar with live
waveform → Stop → review card (play, duration, Re-record, Send) → Send → encrypted
upload bubble with progress → delivered ticks. Receiver sees a voice note bubble, taps
play, Hears audio through earpiece/speaker, can pause/seek or Save explicitly from the
message menu.

### 5.5 Send a photo
S10 → camera icon → (first time: S28 camera) → S13 capture → S13b preview with
optional caption → Send → photo bubble appears; tap opens S15 viewer; Save is
explicit.

### 5.6 Send a file
S10 → attachment sheet → "Photo or file" → system picker → S14 draft card with
filename/size and optional caption → Send → encrypted upload progress → file bubble →
tap opens S16 file card → Open with system app or Save.

### 5.7 Voice / video call
S10 → voice or video icon → S17b Calling → S17c active call (or S18 video) → End call
→ back to S10 with a local call line. Incoming call shows S17a over lock screen or in
app; Accept opens S17c/S18; Decline returns to previous screen and records nothing on
the server.

### 5.8 Verify a contact
S32 First contact, S20 Contact details or S10 overflow → "Verify safety number" → S19
→ compare QR or digits with the contact (or scan their code) → "Mark as verified" →
green shield appears in S32, S10 and S20. If a key changes, S29 banner appears and
verification must be repeated.

### 5.9 Disappearing messages
S10 overflow → "Disappearing messages" → S21 sheet → choose 1 hour / 1 day / 7 days →
Save → system line in chat and small clock/acorn badge in chat header. Both sides see
the setting; messages disappear from both devices after the timer.

### 5.10 Delete identity
S22 Settings → "Delete identity and local history" → S27 → tick acknowledgement →
biometric/PIN confirmation → wipe local encrypted data → S02 Welcome. There is no
backup to restore; the #handle cannot be reclaimed.

### 5.11 Save a copy
S22 Settings → "Save a copy" → S26 → choose Chat history, Photos and voice notes, or
Contacts → system file picker (biometric/PIN if app lock is on) → file saved where the
user chose. Warning shown: saved copies are not protected by Secret Squirrel. No
restore or import is offered in v1.

### 5.12 Report abuse
S10 overflow or S20 Contact settings → "Report abuse" → S33 → choose a reason, optional
description, preview the local conversation snapshot that will be sent, optionally add a
reply email → tick acknowledgement → "Send report and block". The app blocks the
contact locally immediately, uploads the conversation the reporter still has on this
phone with that account, and the relay blocks the reported account from contacting the
reporter again, records the reported account's IP address and restricts it. Anything
deleted or disappeared from the phone is not included, and there is no server chat
history. Normal blocking without a report stays local and sends nothing; the server
never scans chats.

### 5.13 Local contacts
S22 Settings → "Contacts" → S34 → "Add contact" → name plus optional #handle, phone or
email → saved encrypted on device only. No system address-book permission or upload.
"Find" runs one exact lookup against opted-in users and opens S32.

---

## 6. Accessibility and inclusive design

- Minimum touch target 48×48dp for every control, including message action buttons and
  call controls.
- Text scales to 200%; no fixed-height containers that clip text. Message bubbles grow
  and wrap.
- Contrast ratios: 4.5:1 for body/UI text and 3:1 for large text and icons in both
  themes; verify with a contrast checker.
- Colour is never the only signal: verified/unverified, sending/delivered/read,
  recording, and destructive actions all include icons or text.
- TalkBack labels for every icon button and meaningful image; illustrations are marked
  decorative or given a short description.
- Voice note controls announce state and duration; playback progress has an accessible
  value.
- Haptic feedback on record start/stop, send, and incoming call; all haptics respect
  system settings.
- Respect system "Remove animations" and reduce-motion settings; no essential
  information is carried by animation.
- Support right-to-left layouts; mirror bubbles? Keep sender side consistent with
  layout direction while preserving timestamps/icons.
- Keyboard navigation on devices with keyboards and switch access; focus order matches
  visual order.
- Large-text and colour-blind checks are part of the asset handoff checklist.

---

## 7. Screen checklist

| # | Screen | Required for v1 |
|---|---|---|
| S01 | Splash / launch | Yes |
| S02 | Welcome / onboarding | Yes |
| S03 | Create identity — display name, #handle and avatar | Yes |
| S04 | App lock setup (biometric/PIN) | Yes |
| S05 | Local-only notice (no recovery) | Yes |
| S06 | Unlock / app lock | Yes |
| S07 | Chats (empty and populated) | Yes |
| S08 | Invite / My code and handle | Yes |
| S09 | QR scanner | Yes |
| S10 | Conversation / chat | Yes |
| S11 | Voice memo recorder and review | Yes |
| S12 | Voice note bubble states | Yes (inside S10) |
| S13 | Camera and photo preview | Yes |
| S14 | Attachment picker and draft preview | Yes |
| S15 | Photo / media viewer | Yes |
| S16 | Document / file card | Yes |
| S17 | Voice call (incoming, outgoing, active) | Yes |
| S18 | Video call | Yes |
| S19 | Safety number / verify contact | Yes |
| S20 | Contact / chat settings | Yes |
| S21 | Disappearing messages selector | Yes |
| S22 | Settings | Yes |
| S23 | Security explainer | Yes |
| S24 | Blocked contacts | Yes |
| S25 | Edit profile (optional phone/email) | Yes |
| S26 | Save a copy / export | Yes |
| S27 | Delete identity and history | Yes |
| S28 | Permission rationale sheets | Yes |
| S29 | Key change warning | Yes |
| S30 | Offline, loading and error states | Yes |
| S31 | Find someone / search (name, #handle, phone or email) | Yes |
| S32 | First contact — is this the right person? | Yes |
| S33 | Report abuse — collect local chat, auto-block, record/restrict IP | Yes |
| S34 | Contacts / local address book | Yes |

---

## 8. Open design decisions

**Identity model is locked (2026-12-21):** no mandatory phone number or email; no
account recovery, cloud backup or restore; auto-generated unique two-word `#handle`
(e.g. `#pinkelephant`) is the permanent account address; display name is separate,
optional, changeable and non-unique; one identity per installation; optional profile
phone/email with off-by-default discovery and optional local contacts; name/phone/email
search is opt-in; first contact goes through S32 and safety-number verification;
abuse reports are explicit and never automatic.

1. **Mascot names in UI:** the delivered assets name the characters Shadow, Pip,
   Chatter, Dash, Professor and Vix. Keep them as asset/design names or show them in
   the UI? Recommendation: use them as design names only; the UI stays focused on
   "Secret Squirrel".
2. **Duplicate-account throttling:** choose the default anti-duplicate mix (one
   identity per install + server rate limits; Play Integrity throttling on Play
   installs; optional invite codes if abuse appears). Confirm before server work.
3. **Call history:** show a local "Voice call · 02:14" line in the conversation, or no
   call line at all? Recommendation: local-only line, clearly not a recording.
4. **Voice note maximum length:** 5 minutes is proposed; confirm whether 1 minute,
   5 minutes or longer is preferred.
5. **Waveform style:** live input waveform while recording; stored envelope waveform
   or evenly spaced bars for playback. Recommendation: stored bar amplitudes for
   accurate seeking.
6. **Theme default:** follow system light/dark; confirm whether the dark theme should be
   the brand default in marketing screenshots.
7. **Avatar source:** delivered preset avatars only for v1; photo avatars later.
8. **Link handling:** no automatic URL previews and no in-app browser in v1; links open
   in the system browser after a confirmation. Confirm this is acceptable.
9. **Handle word list and limits:** propose 2,000+ filtered simple words, an optional
   two-digit suffix on collision, a small reroll limit at creation, and rate-limited
   search (e.g. 30 lookups per minute per account). Confirm exact numbers before
   implementation.
10. **Save a copy formats:** readable text/JSON for chats, original files for media,
    CSV/vCard for contacts; no in-app restore in v1. Confirm whether password-protected
    export archives should be offered later.
11. **Abuse-report retention:** confirm how long reports and the attached local
    conversation snapshot are kept and who can review them; no automatic chat scanning.
12. **Optional phone/email lookup:** normalization, keyed-hash scheme and rate limits;
    confirm before server work.
13. **Reported-IP restriction:** confirm duration and scope (block from contacting the
    reporter only, or also block new identities/service for a period) and how shared
    NAT/CGNAT and VPN evasion are handled. Confirm whether the reporter can preview and
    redact their own messages before sending the conversation snapshot.

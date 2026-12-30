# Moving to OpenMLS 0.10

**A phone that has opened this version cannot go back to an older one.** The database is moved to a
new layout the first time the app opens it. Test on phones that can lose their chats before it goes
to everyone, and never roll a release back past it.

Dependabot's update changed one of five parts that only work as a set. This changes all five, plus
`rusqlite`, and one line in `group_hop_key`, whose result now comes wrapped.

Checked on a computer with the real libraries of both versions, 0.9.2 and 0.10.0:

- One to one chats between every mix of old and new, both ways.
- Three person groups in all eight mixes, with an old and a new phone joining and being removed. A
  removed phone could not read what came after.
- A phone updating in the middle of a chat and a group: same identity and members, a message sent
  before the update still opened after it, and invite keys made before it still worked.
- `cargo test` (28 tests) and the app's 41 messaging tests.

Still needed: the Android build in CI, and an update over 0.5.x on real phones with existing chats.

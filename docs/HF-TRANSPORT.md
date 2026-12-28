# HF experimental transport (withheld from release)

**HF experimental transport — withheld from release.** Encrypted payload delivery has not demonstrated
sufficient reliability under test conditions. Further validation is required before integration into
production.

This is a bandwidth decision: the current HF approach is not utilising the correct frequencies for the
payload required for encryption over HF. With a suitable HF stack it would be a good option. External
testing on a separate stack from 5 W to 50 W worked well and was very secure, with rotating encryption
and a required sync exchange.

**TEKs and KEKs must be handled separately.** Even where broadcasting TEKs is convenient, shipping
KEKs over the same device that is doing the encrypting is not good practice. KEK/TEK rotation can be
programmed by a firmware update; otherwise rotate KEK daily at 10:00 and TEK every 2 hours.

The current app contains only the HF-first channel-hopping engine and HF bearer placeholder; there is
no HF radio stack, and HF is never selected for live traffic. Nothing in this section claims the app
currently transmits or receives over HF.

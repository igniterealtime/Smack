The OpenPGP stores no longer use a changed key or trust state that could not be saved, and `OpenPgpStore.setTrust()` with `Trust.undecided` or `null` removes the trust record.

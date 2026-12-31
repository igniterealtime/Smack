Fix a `NullPointerException` in `login()` if the FAST (XEP-0484) token was deleted at the same time, and never hand the token to a SASL mechanism it was not issued for.

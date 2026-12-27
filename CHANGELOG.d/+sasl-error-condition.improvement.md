Add `SASLErrorException.getSASLError()`, which returns the error condition for SASL and for SASL2. Use it instead of `getSASLFailure()`, which returns `null` if SASL2 was used.

Fix `SASLErrorException.getTexts()` always being empty if SASL was used, even if the server sent a descriptive text. The text is now also part of the exception message.

`OpenPgpMessage.getState()` no longer declares `IOException` and `XmlPullParserException`, which it never throws. Remove `catch` blocks that only exist because of them.

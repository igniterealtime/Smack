Fix multiple race conditions in `XmppTcpTransportModule` which caused data not to be sent, and `connect()` or `login()` to fail or block.

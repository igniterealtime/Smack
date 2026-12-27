Do not send the stream open in many small pieces in `XmppTcpTransportModule`, as some servers, for example Prosody 13.0.1, do not respond to it.

Always reset the state of `XMPPTCPConnection` on shutdown. Previously, `ReconnectionManager` could stop after a failed attempt if there was a stream which could be resumed.

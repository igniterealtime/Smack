Fix `XMPPTCPConnection` reporting that the outgoing queue is full, although the stanza was put into the queue, if only the additional stream management acknowledgement request did not fit in.

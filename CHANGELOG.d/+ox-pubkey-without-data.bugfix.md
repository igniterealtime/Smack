A `<pubkey/>` element without `<data/>` is no longer parsed beyond its end. It is now treated like a key without content, so that the other keys of the contact are still fetched.

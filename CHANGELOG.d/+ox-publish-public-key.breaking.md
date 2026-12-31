Remove `OpenPgpPubSubUtil.publishPublicKey()`. Use `OpenPgpKeyNodes.announce()`, which gets the `OpenPgpProvider` that merges the key with the published version.

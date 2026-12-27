Fix `ErrorIQ.builder(StanzaError)` causing all IQs that are created afterwards to be of type `error` by default, which, for example, prevented the roster from being loaded.

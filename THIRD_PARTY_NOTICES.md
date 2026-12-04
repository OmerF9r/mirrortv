# Third-party code

`app/src/main/java/com/github/serezhka/airplay/**` is vendored from
[serezhka/java-airplay](https://github.com/serezhka/java-airplay) v1.1.1 (MIT License),
the Java implementation of the AirPlay receiver protocol (pairing, FairPlay handshake,
mirror stream decryption, RTSP control). It is copied in source form so it can be patched to
run on Android:

- NIO-only Netty transport (no native epoll)
- mDNS advertising without Java 9+ stream APIs, with a stable device id (Android hides MAC addresses)
- Replaced Java 11+/21 APIs that are missing on older Android releases
  (`HexFormat`, `InputStream.readAllBytes`, `Matcher.results`, `Stream.toList`, ...)

See the upstream repository for the full license text and copyright.

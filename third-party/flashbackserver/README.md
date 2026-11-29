# FlashbackServer compatibility build

The report bundle includes Zeffut's MIT-licensed FlashbackServer. The compatibility patch gives it a distinct packet handler and `/flashbackserverreplay` command so it can run alongside SimplyFlashback. Telemetry is off by default. [Upstream source](https://github.com/Zeffut/FlashbackServer/tree/2a1549593b78b4bce3cb3f9d48f9869d4e39c513)

Apply `paper26.3-b238.patch` to upstream commit `2a1549593b78b4bce3cb3f9d48f9869d4e39c513` with `git apply`. The bundled JAR compiles `core/src/main/java` and `nms/v26_3/src/main/java` with JDK 25 against Paper 26.3 build 238's patched server JAR and runtime libraries. It includes `core/src/main/resources`, with `${version}` in `plugin.yml` set to `1.2.4-lc.1`, and the original MIT license.

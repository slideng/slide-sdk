# Slide SDK for Java (Swing + Android)

Client libraries for **https://slide.com.ng** (the `server.js` + web page you already run). A Swing app, an Android app
and a browser can sit in the same room: same signaling events, same "perfect negotiation", same 3 media slots
(mic, camera, screen), same data channel for files, same host controls and AI-notes audio.

| Artifact | For | Depends on |
|---|---|---|
| `ng.com.slide:slide-core` | shared protocol/logic, pure Java 8 | socket.io-client |
| `ng.com.slide:slide-desktop` | **Swing / JVM 11+** (Windows, macOS, Linux) | core + webrtc-java |
| `ng.com.slide:slide-android` | **native Android** (AAR, minSdk 26) | core + libwebrtc (stream-webrtc-android) |

Why three: desktop WebRTC (`dev.onvoid.webrtc`, JNI) cannot run on Android, which needs `org.webrtc`. All the Slide
logic lives in `slide-core`; each platform module is only a `MediaEngine`.

## Consume it

```kotlin
// Swing / JVM (Gradle)             // Maven: <groupId>ng.com.slide</groupId><artifactId>slide-desktop</artifactId><version>1.0.0</version>
implementation("ng.com.slide:slide-desktop:1.0.0")

// Android
implementation("ng.com.slide:slide-android:1.0.0")
```
If the desktop app throws `UnsatisfiedLinkError`, add the native classifier for your OS from webrtc-java
(e.g. `dev.onvoid.webrtc:webrtc-java:0.8.0:windows-x86_64`).

## Swing

```java
DesktopMediaEngine engine = new DesktopMediaEngine();
SlideClient client = new SlideClient(SlideClient.DEFAULT_SERVER, engine, SlideSwing.onEdt(new SlideListener() {
    @Override public void onChat(ChatMessage m) { chatArea.append(m.senderName + ": " + m.text + "\n"); }
    @Override public void onParticipantJoined(Participant p) { engine.setRemoteVideoSink(p.getId(), VideoKind.CAMERA, panel); }
}));
client.join("weekly-sync", "Ada", "ada@example.com").get();   // email = optional, receives the AI notes
client.setCameraEnabled(true);
```
See `examples/SwingDemo.java` for a runnable window.

## Android

```java
// RECORD_AUDIO (and CAMERA) must be granted first.
AndroidMediaEngine engine = new AndroidMediaEngine(this);
SurfaceViewRenderer remote = findViewById(R.id.remote);
remote.init(engine.eglContext(), null);

SlideClient client = new SlideClient(SlideClient.DEFAULT_SERVER, engine, SlideAndroid.onMainThread(new SlideListener() {
    @Override public void onParticipantJoined(Participant p) { engine.attachRemoteVideo(p.getId(), VideoKind.CAMERA, remote); }
    @Override public void onChat(ChatMessage m) { /* update UI */ }
}));
client.join("weekly-sync", "Ada", null).whenComplete((r, err) -> { /* r.peers: attach their video too */ });
client.setCameraEnabled(true);
```
Screen share: get the `MediaProjection` result Intent, call `engine.setScreenCapturePermission(intent)`
(Android 10+: from a foreground service of type `mediaProjection`), then `client.startScreenShare("screen")`.

## API (SlideClient)

`join` · `leave` · `close` · `setMuted` · `setHandRaised` · `sendChat` · `muteAll` (host) · `endMeeting` (host, completes after
AI notes are emailed) · `setCameraEnabled` · `screenSources`/`startScreenShare`/`stopScreenShare` · `sendFile` (≤25 MB, P2P) ·
`participants` · `self` · `isHost` · `inviteLink` · static `newRoomCode()`. Events: see `SlideListener` (all methods optional).
Invite links are `https://slide.com.ng/meet/<code>` which your web page already understands.

Notes: a `SlideClient` is single-use and closes its `MediaEngine`. Room codes are 3–40 chars `[a-z0-9-]`. Callbacks come from
background threads; use the `onEdt` / `onMainThread` wrappers. Rooms hold 8 people (server `MAX_PER_ROOM`), links expire per the
server's `LINK_TTL_HOURS`.

## Publish to Maven Central

1. Create an account at https://central.sonatype.com and **verify the namespace `ng.com.slide`**
   (it maps to your domain `slide.com.ng`; verify by adding the DNS TXT record Central shows you).
2. Generate a GPG key, publish its public key to keyserver.ubuntu.com.
3. Put credentials in `~/.gradle/gradle.properties`: `mavenCentralUsername`, `mavenCentralPassword`
   (Central user token), `signingInMemoryKey`, `signingInMemoryKeyPassword`.
4. Replace `YOUR_ORG` in the three `build.gradle.kts` SCM blocks, add a `LICENSE` file (Apache-2.0 assumed in the POM).
5. Once: `gradle wrapper`. Then `./gradlew publishToMavenCentral` (add `--no-configuration-cache` if asked), release in the portal.

No Central account yet? Push to GitHub, tag `v1.0.0`, and use https://jitpack.io as a stopgap.

## Status / honesty

Written against the protocol in your `server.js` and `index.html`, but **not compiled or run** in the environment that produced it
(no JDK or Maven access). Expect to fix a few compile-level details in the platform modules, mostly around exact
webrtc-java / stream-webrtc API names for your pinned versions. Test web ↔ Swing ↔ Android calls before releasing 1.0.0.
Known limits: audio-level (speaking) indicators and audio-device selection are not exposed; Android screen share is one-shot per permission.

# Slide SDK for Java

Java client libraries for **[Slide](https://slide.com.ng)** audio and video meetings. Add calling to a **Swing** desktop app or a **native Android** app. Participants on the web, Swing and Android can all sit in the same room.

[![Maven Central](https://img.shields.io/maven-central/v/ng.com.slide/slide-core?label=Maven%20Central)](https://central.sonatype.com/namespace/ng.com.slide)
[![License](https://img.shields.io/badge/license-Apache%202.0-blue.svg)](LICENSE)

> **Status:** release candidate `1.0.0-rc1`. The API may change before `1.0.0`. Please [open an issue](https://github.com/slideng/slide-sdk/issues) if something breaks.

## Features

- Audio calls, camera video and screen sharing
- Room chat and peer-to-peer file transfer (up to 25 MB)
- Mute, raise hand, and host controls (mute everyone, end the meeting for all)
- AI meeting notes: the room creator gets a summary, decisions, action items and recommendations by email
- Invite links that open in the Slide web app: `https://slide.com.ng/meet/<room-code>`

## Modules

| Artifact | Use it for | Requires |
|---|---|---|
| `ng.com.slide:slide-desktop` | Swing and other desktop JVM apps (Windows, macOS, Linux) | Java 11+ |
| `ng.com.slide:slide-android` | Native Android apps (AAR) | minSdk 26 |
| `ng.com.slide:slide-core` | Shared protocol code. Pulled in automatically by the two above | Java 8+ |

Desktop and Android use different WebRTC libraries, so each has its own module. The Slide logic is the same in both.

## Install

### Swing / desktop (Gradle)

```kotlin
dependencies {
    implementation("ng.com.slide:slide-desktop:1.0.0-rc1")
}
```

### Swing / desktop (Maven)

```xml
<dependency>
  <groupId>ng.com.slide</groupId>
  <artifactId>slide-desktop</artifactId>
  <version>1.0.0-rc1</version>
</dependency>
```

If your app fails at startup with `UnsatisfiedLinkError`, add the native library for your operating system from [webrtc-java](https://github.com/devopvoid/webrtc-java), for example:

```kotlin
implementation("dev.onvoid.webrtc:webrtc-java:0.8.0:windows-x86_64")
```

### Android

```kotlin
dependencies {
    implementation("ng.com.slide:slide-android:1.0.0-rc1")
}
```

Make sure `mavenCentral()` and `google()` are in your repositories. The library's manifest already declares `INTERNET`, `RECORD_AUDIO`, `CAMERA` and `MODIFY_AUDIO_SETTINGS`. You still have to ask the user for `RECORD_AUDIO` (and `CAMERA` before turning video on) at runtime.

## Quick start: Swing

```java
DesktopMediaEngine engine = new DesktopMediaEngine();
VideoPanel remoteVideo = new VideoPanel();
VideoPanel myVideo = new VideoPanel();
myVideo.setMirror(true);
engine.setLocalCameraSink(myVideo);

// SlideSwing.onEdt delivers callbacks on the Swing event thread
SlideClient client = new SlideClient(SlideClient.DEFAULT_SERVER, engine,
    SlideSwing.onEdt(new SlideListener() {
        @Override public void onParticipantJoined(Participant p) {
            engine.setRemoteVideoSink(p.getId(), VideoKind.CAMERA, remoteVideo);
        }
        @Override public void onChat(ChatMessage m) {
            chatArea.append(m.senderName + ": " + m.text + "\n");
        }
        @Override public void onError(String message) {
            JOptionPane.showMessageDialog(null, message);
        }
    }));

// The email is optional. It receives the AI notes when the meeting ends.
JoinResult joined = client.join("weekly-sync", "Ada", "ada@example.com").get();
for (Participant p : joined.peers) {
    engine.setRemoteVideoSink(p.getId(), VideoKind.CAMERA, remoteVideo);
}
client.setCameraEnabled(true);
```

A complete runnable window is in [`examples/SwingDemo.java`](examples/SwingDemo.java).

## Quick start: Android

```java
// 1. Request RECORD_AUDIO (and CAMERA) first.
AndroidMediaEngine engine = new AndroidMediaEngine(this);

SurfaceViewRenderer remoteView = findViewById(R.id.remote);
remoteView.init(engine.eglContext(), null);

// SlideAndroid.onMainThread delivers callbacks on the main thread
SlideClient client = new SlideClient(SlideClient.DEFAULT_SERVER, engine,
    SlideAndroid.onMainThread(new SlideListener() {
        @Override public void onParticipantJoined(Participant p) {
            engine.attachRemoteVideo(p.getId(), VideoKind.CAMERA, remoteView);
        }
        @Override public void onChat(ChatMessage m) { /* update your UI */ }
        @Override public void onError(String message) { /* show a message */ }
    }));

client.join("weekly-sync", "Ada", null).whenComplete((result, error) -> {
    if (error != null) { /* show error.getMessage() */ return; }
    runOnUiThread(() -> {
        for (Participant p : result.peers) {
            engine.attachRemoteVideo(p.getId(), VideoKind.CAMERA, remoteView);
        }
    });
});

client.setCameraEnabled(true);
```

Release resources when the screen closes:

```java
@Override protected void onDestroy() {
    super.onDestroy();
    client.leave();   // also closes the media engine
}
```

### Screen sharing on Android

1. Start a foreground service of type `mediaProjection` (required on Android 10 and later).
2. Launch `MediaProjectionManager.createScreenCaptureIntent()` and pass the result data to `engine.setScreenCapturePermission(data)`.
3. Call `client.startScreenShare("screen")`.

The permission works once. Ask again for each new share.

## Common tasks

### Create or join a room

```java
String room = SlideClient.newRoomCode();             // e.g. "5bg-2bga-vsc"
String link = SlideClient.inviteLink(SlideClient.DEFAULT_SERVER, room);
client.join(room, "Ada", "ada@example.com");
```

Room codes are 3 to 40 characters from `a-z`, `0-9` and `-`. A room holds up to 8 people (a server setting).

### Mute, hand and chat

```java
client.setMuted(true);
client.setHandRaised(true);
client.sendChat("Hello everyone");
```

### Share your screen on desktop

```java
List<ScreenSource> screens = client.screenSources();
client.startScreenShare(screens.get(0).id);
// show it: engine.setRemoteVideoSink(peerId, VideoKind.SCREEN, panel)
client.stopScreenShare();
```

Only one person can share at a time. If someone else is already sharing, `onShareDenied` fires.

### Send a file

```java
client.sendFile(new File("agenda.pdf"), percent -> System.out.println(percent + "%"))
      .thenAccept(count -> System.out.println("Sent to " + count + " people"));
```

Receivers get `onFileProgress` and then `onFileReceived(peerId, senderName, fileName, mime, bytes)`. Small `.txt`, `.csv`, `.pdf`, `.docx` and `.pptx` files are also passed to the AI notes.

### Host controls

```java
if (client.isHost()) {
    client.muteAll();
    client.endMeeting().thenAccept(end -> System.out.println(end.message()));
}
```

`endMeeting()` completes after the AI notes are written and emailed. That can take a little while.

### Leave

```java
client.leave();   // you only. Hosting passes to someone else.
```

## API overview

### `SlideClient`

| Method | Description |
|---|---|
| `join(room, name, email)` | Joins or creates a room. Returns `CompletableFuture<JoinResult>` |
| `leave()` / `close()` | Leaves and releases everything, including the media engine |
| `setMuted(boolean)` | Mutes or unmutes your microphone |
| `setHandRaised(boolean)` | Raises or lowers your hand |
| `setCameraEnabled(boolean)` | Turns your camera on or off. Returns `false` on failure |
| `screenSources()` / `startScreenShare(id)` / `stopScreenShare()` | Screen sharing |
| `sendChat(text)` | Sends a chat message |
| `sendFile(File, IntConsumer)` / `sendFile(name, mime, bytes, IntConsumer)` | Sends a file to everyone (max 25 MB) |
| `muteAll()` | Host only |
| `endMeeting()` | Host only. Ends the meeting for everyone |
| `participants()` / `self()` / `isHost()` | Room state |
| `inviteLink()` | The link to share |
| `setNotesEnabled(boolean)` | AI notes audio on or off. Call before `join` |
| `newRoomCode()` / `inviteLink(server, room)` / `isValidRoomCode(code)` | Static helpers |

A client is **single-use**. After `leave()`, `close()` or the end of a meeting, create a new `SlideClient`.

### `SlideListener`

Every method is optional (all have empty defaults):

`onParticipantJoined`, `onParticipantLeft`, `onParticipantState`, `onHostChanged`, `onChat`, `onFileProgress`, `onFileReceived`, `onPeerConnectionState`, `onForceMute`, `onShareDenied`, `onMeetingEnding`, `onMeetingEnded`, `onDisconnected`, `onError`.

Callbacks arrive on background threads. Wrap your listener with `SlideSwing.onEdt(...)` or `SlideAndroid.onMainThread(...)`, or use `ListenerDispatcher.wrap(listener, executor)` for your own executor.

### Platform engines

| | Desktop (`DesktopMediaEngine`) | Android (`AndroidMediaEngine`) |
|---|---|---|
| Show remote video | `setRemoteVideoSink(peerId, kind, Consumer<BufferedImage>)` | `attachRemoteVideo(peerId, kind, VideoSink)` |
| Show your camera | `setLocalCameraSink(...)` | `attachLocalCamera(...)` |
| Choose camera | `setCameraIndex(i)`, `cameraNames()` | `setUseFrontCamera(bool)`, `switchCamera()` |
| Audio output | system default | `setSpeakerphoneOn(bool)` |

`VideoKind` is `CAMERA` or `SCREEN`. Every participant has both slots.

## How it works

The SDK talks to the same Slide server as the web app (Socket.IO signaling plus peer-to-peer WebRTC), so a browser, a Swing app and an Android phone can be in one room. Audio, video and files go directly between participants. The server relays signaling and receives audio clips for AI notes.

To use your own deployment of the server, pass its address instead of the default:

```java
new SlideClient("https://meet.example.com", engine, listener);
```

## Troubleshooting

| Symptom | Fix |
|---|---|
| `UnsatisfiedLinkError` on desktop | Add the webrtc-java native classifier for your OS (see Install) |
| Calls work on one network but not across networks | The Slide server needs a TURN server (`TURN_SECRET` and `TURN_URLS`) |
| Android: microphone fails at join | Grant `RECORD_AUDIO` before calling `join` |
| "This meeting link has expired" | Links expire after the server's `LINK_TTL_HOURS`. Start a new room |
| "This room is full" | The room holds 8 people by default |
| No video from a participant | Attach a sink or renderer for that `peerId` and `VideoKind` |
| Nothing happens in the UI | You are probably handling a callback off the UI thread. Use the thread wrappers |

## Building from source

Requires JDK 17+ and, for the Android module, the Android SDK (`local.properties` with `sdk.dir=...`).

```
./gradlew :slide-core:build :slide-desktop:build
./gradlew :slide-android:assembleRelease
./gradlew publishToMavenLocal
```

## Contributing

Issues and pull requests are welcome at https://github.com/slideng/slide-sdk.

## License

Apache License 2.0. See [LICENSE](LICENSE).

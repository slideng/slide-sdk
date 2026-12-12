package ng.com.slide.media;

import java.util.concurrent.CompletableFuture;

/**
 * One WebRTC connection to one remote participant. Implementations must create, in this order:
 * (1) the microphone audio sender, (2) a camera video sender, (3) a screen video sender, and
 * (4) a pre-negotiated data channel labelled "files" with id 1 (ordered). The web app uses exactly this layout.
 */
public interface RtcPeer {
    /** createOffer + setLocalDescription. */
    CompletableFuture<Sdp> createOffer();
    /** Roll back a pending local offer if needed, setRemoteDescription(offer), createAnswer, setLocalDescription. */
    CompletableFuture<Sdp> acceptOffer(Sdp offer);
    CompletableFuture<Void> acceptAnswer(Sdp answer);
    void addIceCandidate(IceCandidateInfo candidate);
    /** signalingState == stable */
    boolean isStable();
    void restartIce();
    boolean isChannelOpen();
    long channelBufferedAmount();
    void sendText(String text);
    void sendBinary(byte[] data);
    void close();
}

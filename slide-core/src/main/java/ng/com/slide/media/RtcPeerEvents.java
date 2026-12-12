package ng.com.slide.media;

import ng.com.slide.ConnectionState;

/** Callbacks a platform {@link RtcPeer} sends to the SDK core. May be called from any thread. */
public interface RtcPeerEvents {
    void onNegotiationNeeded();
    void onIceCandidate(IceCandidateInfo candidate);
    void onConnectionState(ConnectionState state);
    void onChannelText(String text);
    void onChannelBinary(byte[] data);
}

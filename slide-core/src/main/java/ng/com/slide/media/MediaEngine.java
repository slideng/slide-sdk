package ng.com.slide.media;

import java.util.List;
import ng.com.slide.IceServerConfig;
import ng.com.slide.ScreenSource;

/**
 * Platform media layer (microphone, camera, screen capture, WebRTC peer connections).
 * Implementations: {@code DesktopMediaEngine} (slide-desktop) and {@code AndroidMediaEngine} (slide-android).
 * Owned by the {@link ng.com.slide.SlideClient} it is given to; single use.
 */
public interface MediaEngine extends AutoCloseable {
    /** Called once when the server accepted you. Start the microphone here. */
    void initialize(List<IceServerConfig> iceServers) throws Exception;
    RtcPeer createPeer(String remoteId, RtcPeerEvents events);
    void setMicEnabled(boolean enabled);
    void setCameraEnabled(boolean on) throws Exception;
    List<ScreenSource> screenSources();
    void startScreenShare(String sourceId) throws Exception;
    void stopScreenShare();
    /** Raw mic audio for AI notes, or null when the platform can't provide it. */
    PcmSource pcmSource();
    @Override void close();
}

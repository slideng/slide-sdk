package ng.com.slide.media;

/** Supplies microphone audio to the AI-notes recorder (16-bit little-endian PCM). */
public interface PcmSource {
    interface Listener { void onPcm(byte[] pcm16le, int sampleRate, int channels); }
    void start(Listener listener) throws Exception;
    void stop();
}

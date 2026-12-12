package ng.com.slide;

import ng.com.slide.media.PcmSource;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Cuts microphone audio into 10 second WAV clips for the server's AI notes (same cadence as the web app). */
final class NotesRecorder implements PcmSource.Listener {
    private static final int CLIP_SECONDS = 10;
    private static final double SILENCE_RMS = 40; // of 32768

    private final PcmSource source;
    private final Consumer<byte[]> emit;
    private final BooleanSupplier muted;
    private final Consumer<String> onError;
    private final ByteArrayOutputStream buf = new ByteArrayOutputStream();
    private int rate, channels;

    NotesRecorder(PcmSource source, Consumer<byte[]> emit, BooleanSupplier muted, Consumer<String> onError) {
        this.source = source; this.emit = emit; this.muted = muted; this.onError = onError;
    }

    void start() {
        try { source.start(this); } catch (Exception e) { onError.accept("AI notes audio is unavailable: " + e.getMessage()); }
    }

    void stop() { try { source.stop(); } catch (Exception ignored) { } }

    @Override public synchronized void onPcm(byte[] pcm, int sampleRate, int ch) {
        if (sampleRate != rate || ch != channels) { buf.reset(); rate = sampleRate; channels = ch; }
        buf.write(pcm, 0, pcm.length);
        if (buf.size() >= rate * channels * 2 * CLIP_SECONDS) {
            byte[] clip = buf.toByteArray(); buf.reset();
            if (!muted.getAsBoolean() && rms(clip) >= SILENCE_RMS) emit.accept(wav(clip, rate, channels));
        }
    }

    private static double rms(byte[] pcm) {
        long sum = 0; int n = pcm.length / 2;
        if (n == 0) return 0;
        for (int i = 0; i + 1 < pcm.length; i += 2) { int s = (short) ((pcm[i] & 0xff) | (pcm[i + 1] << 8)); sum += (long) s * s; }
        return Math.sqrt(sum / (double) n);
    }

    static byte[] wav(byte[] pcm, int rate, int ch) {
        ByteBuffer b = ByteBuffer.allocate(44 + pcm.length).order(ByteOrder.LITTLE_ENDIAN);
        b.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(36 + pcm.length).put("WAVE".getBytes(StandardCharsets.US_ASCII));
        b.put("fmt ".getBytes(StandardCharsets.US_ASCII)).putInt(16).putShort((short) 1).putShort((short) ch).putInt(rate)
                .putInt(rate * ch * 2).putShort((short) (ch * 2)).putShort((short) 16);
        b.put("data".getBytes(StandardCharsets.US_ASCII)).putInt(pcm.length).put(pcm);
        return b.array();
    }
}

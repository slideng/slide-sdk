package ng.com.slide.desktop;

import ng.com.slide.media.PcmSource;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.TargetDataLine;
import java.util.Arrays;

/** Captures the default microphone with javax.sound (16 kHz mono) for the AI notes. */
public final class JavaSoundPcmSource implements PcmSource {
    private volatile boolean running;
    private TargetDataLine line;
    private Thread thread;

    @Override public synchronized void start(final Listener listener) throws Exception {
        if (running) return;
        final AudioFormat f = new AudioFormat(16000f, 16, 1, true, false);
        line = AudioSystem.getTargetDataLine(f);
        line.open(f);
        line.start();
        running = true;
        thread = new Thread(() -> {
            byte[] buf = new byte[3200]; // 100 ms
            while (running) {
                int n = line.read(buf, 0, buf.length);
                if (n > 0) listener.onPcm(Arrays.copyOf(buf, n), 16000, 1);
            }
        }, "slide-notes-mic");
        thread.setDaemon(true);
        thread.start();
    }

    @Override public synchronized void stop() {
        running = false;
        if (line != null) { try { line.stop(); line.close(); } catch (Exception ignored) { } line = null; }
    }
}

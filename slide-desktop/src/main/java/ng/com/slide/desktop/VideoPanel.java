package ng.com.slide.desktop;

import javax.swing.JComponent;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.util.function.Consumer;

/** Swing component that shows video frames, letter-boxed. Pass it as a sink: {@code engine.setRemoteVideoSink(id, kind, panel)}. */
public class VideoPanel extends JComponent implements Consumer<BufferedImage> {
    private volatile BufferedImage image;
    private volatile boolean mirror;

    public VideoPanel() { setOpaque(true); setBackground(Color.BLACK); setPreferredSize(new Dimension(320, 240)); }

    /** Mirror horizontally (use for your own camera preview). */
    public void setMirror(boolean mirror) { this.mirror = mirror; }

    @Override public void accept(BufferedImage frame) { image = frame; repaint(); }

    public void clear() { image = null; repaint(); }

    @Override protected void paintComponent(Graphics g) {
        g.setColor(getBackground());
        g.fillRect(0, 0, getWidth(), getHeight());
        BufferedImage img = image;
        if (img == null) return;
        double s = Math.min(getWidth() / (double) img.getWidth(), getHeight() / (double) img.getHeight());
        int w = (int) (img.getWidth() * s), h = (int) (img.getHeight() * s);
        int x = (getWidth() - w) / 2, y = (getHeight() - h) / 2;
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        if (mirror) g2.drawImage(img, x + w, y, -w, h, null); else g2.drawImage(img, x, y, w, h, null);
        g2.dispose();
    }
}

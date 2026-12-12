package ng.com.slide.desktop;

import ng.com.slide.ListenerDispatcher;
import ng.com.slide.SlideListener;

import javax.swing.SwingUtilities;

public final class SlideSwing {
    private SlideSwing() { }
    /** Delivers every {@link SlideListener} callback on the Swing event thread. */
    public static SlideListener onEdt(SlideListener listener) { return ListenerDispatcher.wrap(listener, SwingUtilities::invokeLater); }
}

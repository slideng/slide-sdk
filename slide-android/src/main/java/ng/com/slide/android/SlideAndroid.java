package ng.com.slide.android;

import android.os.Handler;
import android.os.Looper;
import ng.com.slide.ListenerDispatcher;
import ng.com.slide.SlideListener;

public final class SlideAndroid {
    private SlideAndroid() { }
    /** Delivers every {@link SlideListener} callback on the Android main thread. */
    public static SlideListener onMainThread(SlideListener listener) {
        final Handler h = new Handler(Looper.getMainLooper());
        return ListenerDispatcher.wrap(listener, h::post);
    }
}

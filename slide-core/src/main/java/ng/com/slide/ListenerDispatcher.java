package ng.com.slide;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.concurrent.Executor;

/** Re-dispatches every {@link SlideListener} callback on an executor (UI thread, for instance). */
public final class ListenerDispatcher {
    private ListenerDispatcher() { }

    public static SlideListener wrap(final SlideListener target, final Executor executor) {
        return (SlideListener) Proxy.newProxyInstance(SlideListener.class.getClassLoader(), new Class<?>[]{SlideListener.class},
                (proxy, method, args) -> {
                    if (method.getDeclaringClass() == Object.class) return method.invoke(target, args);
                    executor.execute(() -> {
                        try { method.invoke(target, args); }
                        catch (InvocationTargetException e) { Thread.currentThread().getUncaughtExceptionHandler().uncaughtException(Thread.currentThread(), e.getCause()); }
                        catch (Exception ignored) { }
                    });
                    return null;
                });
    }
}

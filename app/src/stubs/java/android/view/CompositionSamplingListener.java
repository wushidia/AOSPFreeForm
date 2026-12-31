package android.view;

import android.graphics.Rect;
import java.util.concurrent.Executor;

public abstract class CompositionSamplingListener {
    public CompositionSamplingListener(Executor executor) {}

    public abstract void onSampleCollected(float medianLuma);

    public static void register(CompositionSamplingListener listener, int displayId,
            SurfaceControl stopLayer, Rect samplingArea) {}

    public void destroy() {}
}

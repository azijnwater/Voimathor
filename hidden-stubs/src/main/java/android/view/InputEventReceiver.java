package android.view;

import android.os.Looper;

public abstract class InputEventReceiver {
    public InputEventReceiver(InputChannel inputChannel, Looper looper) {
        throw new RuntimeException("stub");
    }

    public void onInputEvent(InputEvent event) {
        throw new RuntimeException("stub");
    }

    public final void finishInputEvent(InputEvent event, boolean handled) {
        throw new RuntimeException("stub");
    }

    public void dispose() {
        throw new RuntimeException("stub");
    }
}

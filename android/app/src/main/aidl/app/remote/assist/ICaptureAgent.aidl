package app.remote.assist;
import android.os.ParcelFileDescriptor;
interface ICaptureAgent {
    boolean ready() = 0;
    void start(in ParcelFileDescriptor output, int maxSize, int fps, int bitrate) = 1;
    void stop() = 2;
    boolean wake() = 3;
    boolean isLocked() = 4;
    int submitPin(in byte[] digits) = 5;
    void cancelSecureInput() = 6;
    boolean navigate(int keyCode) = 7;
    boolean gesture(int x, int y, int endX, int endY, int duration) = 8;
    void startOwned(in ParcelFileDescriptor output, int maxSize, int fps, int bitrate, String owner) = 9;
    void stopOwned(String owner) = 10;
    boolean prepareUnlock() = 11;
    boolean prepareComponent(in ParcelFileDescriptor component) = 12;
    boolean isSecureLock() = 13;
    boolean dismissNoPasswordLock() = 14;
    void destroy() = 16777114;
}

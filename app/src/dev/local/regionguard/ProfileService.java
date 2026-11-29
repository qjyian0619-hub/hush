package dev.local.regionguard;

import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;
import io.github.libxposed.service.XposedService;
import io.github.libxposed.service.XposedServiceHelper;

/**
 * Holds the LSPosed service binder, which the framework hands to this process once, when it starts.
 * If that binder fails, the process retires once its replies are out; bridge.sh retries, and the
 * retry starts a new process that receives a new binder.
 */
final class ProfileService implements XposedServiceHelper.OnServiceListener {
    private static final long BIND_TIMEOUT_MS = 5_000;
    private static final long REPLY_GRACE_MS = 100;
    private static final ProfileService CONNECTION = new ProfileService();

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable retire = this::retireIfIdle;
    private XposedService service;
    private IllegalStateException failure;
    private int pendingCalls;

    private ProfileService() {
        XposedServiceHelper.registerListener(this);
    }

    static XposedService await() throws InterruptedException {
        return CONNECTION.awaitService();
    }

    private synchronized XposedService awaitService() throws InterruptedException {
        long deadline = SystemClock.elapsedRealtime() + BIND_TIMEOUT_MS;
        while (service == null) {
            if (failure != null) throw failure;
            long remaining = deadline - SystemClock.elapsedRealtime();
            if (remaining <= 0) throw loseConnection(null, "LSPosed did not connect", null);
            wait(remaining);
        }
        return service;
    }

    @Override public synchronized void onServiceBind(XposedService connected) {
        service = connected;
        failure = null;
        main.removeCallbacks(retire);
        notifyAll();
    }

    @Override public synchronized void onServiceDied(XposedService disconnected) {
        if (service == disconnected) loseConnection(disconnected, "LSPosed disconnected", null);
    }

    /** Gives up on a binder that failed; the returned exception is the reply for the current call. */
    static IllegalStateException discard(XposedService service, String reason, Throwable cause) {
        return CONNECTION.loseConnection(service, reason, cause);
    }

    private synchronized IllegalStateException loseConnection(XposedService expected, String reason, Throwable cause) {
        if (failure != null) return failure;
        if (service != expected) return new IllegalStateException(reason, cause);
        service = null;
        // bridge.sh looks for "restarting pid=" to wait for this process before it retries.
        failure = new IllegalStateException(reason + "; backend restarting pid=" + Process.myPid(), cause);
        notifyAll();
        scheduleRetire();
        return failure;
    }

    static void confirmConnected(XposedService expected) {
        synchronized (CONNECTION) {
            if (CONNECTION.failure != null) throw CONNECTION.failure;
            if (CONNECTION.service != expected) throw new IllegalStateException("LSPosed connection changed during the call");
        }
    }

    static void callStarted() {
        synchronized (CONNECTION) { CONNECTION.pendingCalls++; }
    }

    static void callFinished() {
        synchronized (CONNECTION) {
            CONNECTION.pendingCalls--;
            CONNECTION.scheduleRetire();
        }
    }

    private void scheduleRetire() {
        if (failure == null || pendingCalls != 0) return;
        main.removeCallbacks(retire);
        main.postDelayed(retire, REPLY_GRACE_MS);
    }

    private synchronized void retireIfIdle() {
        if (failure == null || pendingCalls != 0) return;
        Log.w("RegionGuard", "[RegionGuard] " + failure.getMessage());
        Process.killProcess(Process.myPid());
    }
}

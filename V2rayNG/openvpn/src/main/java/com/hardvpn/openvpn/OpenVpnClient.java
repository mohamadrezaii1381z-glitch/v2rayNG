package com.hardvpn.openvpn;

/**
 * One OpenVPN session on the OpenVPN 3 core.
 *
 * <p>Create it, call {@link #run} on a worker thread, and call {@link #close} after that call
 * returned. Every other method may be called from any thread at any time; after {@link #close}
 * they do nothing.
 */
public final class OpenVpnClient {

    /** Called on the thread that runs {@link #run}. */
    public interface Callback {
        /** @param name an OpenVPN 3 event name, such as CONNECTED or RECONNECTING. */
        void onEvent(String name, boolean fatal);

        /** Keeps the socket to the server outside the tunnel. */
        boolean protect(int fd);

        boolean tunNew();

        boolean tunAddress(String address, int prefix);

        boolean tunRoute(String address, int prefix);

        boolean tunExcludeRoute(String address, int prefix);

        boolean tunDns(String address, int unused);

        boolean tunSearchDomain(String domain, int unused);

        boolean tunMtu(int mtu);

        /** @return a detached descriptor that the core closes itself, or -1. */
        int tunEstablish();
    }

    static {
        System.loadLibrary("hardvpn-openvpn");
    }

    private long handle;

    public OpenVpnClient(Callback callback) {
        handle = nativeCreate(callback);
    }

    /**
     * Connects and blocks until the session ended.
     *
     * @return false when it ended because of an error.
     */
    public boolean run(byte[] profile, byte[] username, byte[] password) {
        final long current;
        synchronized (this) {
            current = handle;
        }
        return current != 0 && nativeRun(current, profile, username, password);
    }

    public synchronized void stop() {
        if (handle != 0) nativeStop(handle);
    }

    /** Stops reconnection attempts while the device is offline. */
    public synchronized void pause() {
        if (handle != 0) nativePause(handle);
    }

    public synchronized void resume() {
        if (handle != 0) nativeResume(handle);
    }

    /** Opens a new connection to the server, for example after a network change. */
    public synchronized void reconnect() {
        if (handle != 0) nativeReconnect(handle);
    }

    /** @return bytes received and bytes sent. */
    public synchronized long[] traffic() {
        return handle != 0 ? nativeTraffic(handle) : new long[]{0L, 0L};
    }

    /** Must not be called while {@link #run} is still running. */
    public synchronized void close() {
        if (handle != 0) nativeDestroy(handle);
        handle = 0;
    }

    private static native long nativeCreate(Callback callback);

    private static native boolean nativeRun(long handle, byte[] profile, byte[] username, byte[] password);

    private static native void nativeStop(long handle);

    private static native void nativePause(long handle);

    private static native void nativeResume(long handle);

    private static native void nativeReconnect(long handle);

    private static native long[] nativeTraffic(long handle);

    private static native void nativeDestroy(long handle);
}

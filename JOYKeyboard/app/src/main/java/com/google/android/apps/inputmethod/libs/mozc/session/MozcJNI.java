package com.google.android.apps.inputmethod.libs.mozc.session;

/**
 * JNI bridge required by Mozc's Android native library. Keep this exact fully-qualified
 * class name: the upstream native initializer looks it up by name and registers these methods.
 */
public final class MozcJNI {
    private MozcJNI() {}
    public static native boolean initialize();
    public static native byte[] evalCommand(byte[] command);
    public static native boolean onPostLoad(String userProfileDirectoryPath, String dataFilePath);
    public static native boolean setEncryptionKey(byte[] key);
    public static native String getDataVersion();
}

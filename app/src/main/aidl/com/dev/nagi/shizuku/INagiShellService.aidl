package com.dev.nagi.shizuku;

import com.dev.nagi.shizuku.IShellLineCallback;

interface INagiShellService {
    int getUid() = 1;
    String runCommand(String script, long timeoutMs) = 2;
    int runStreamingWithId(int streamId, String script, long timeoutMs, IShellLineCallback callback) = 5;
    void cancelStream(int streamId) = 6;
    void cancelActive() = 4;
    void destroy() = 16777114;
}

// SPDX-License-Identifier: Apache-2.0
// Adapted from DSH-Android's IShellService.aidl (f38c8bc).
package ai.nuphos.phonecontrol;

import android.content.ComponentName;
import android.os.Bundle;

interface IShizukuDisplay {
    void destroy() = 16777114;
    int createDisplay(IBinder owner, int width, int height, int dpi) = 1;
    void releaseDisplay(int displayId) = 2;
    @nullable Bundle foreground(int displayId) = 3;
    Bundle launch(int displayId, in ComponentName component) = 4;
    Bundle move(int taskId, int sourceDisplayId, String packageName, int destinationDisplayId) = 5;
    void back(int displayId, int taskId, String packageName) = 6;
    @nullable byte[] capture(int displayId, int taskId, String packageName, int maxWidth) = 7;
}

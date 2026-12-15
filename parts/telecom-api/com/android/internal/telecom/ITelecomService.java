// SPDX-License-Identifier: Apache-2.0
package com.android.internal.telecom;

import android.os.IBinder;
import android.os.IInterface;
import android.os.RemoteException;

/**
 * Compile-only signatures for the platform Binder API used by Dash Parts.
 * No transaction numbers, Java implementation or proxy is shipped. The boot
 * class path supplies both types. Keep in sync with ITelecomService.aidl.
 */
public interface ITelecomService extends IInterface {
    boolean isInManagedCall(String callingPackage, String callingFeatureId) throws RemoteException;
    boolean isInEmergencyCall() throws RemoteException;

    abstract class Stub {
        public static native ITelecomService asInterface(IBinder binder);
    }
}

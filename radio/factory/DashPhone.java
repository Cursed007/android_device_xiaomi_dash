// SPDX-License-Identifier: Apache-2.0
package org.dash.radio;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.AsyncResult;
import android.os.Message;
import android.provider.Settings;
import android.telecom.TelecomManager;
import android.telephony.TelephonyManager;
import com.android.internal.telephony.CommandsInterface;
import com.android.internal.telephony.GsmCdmaPhone;
import com.android.internal.telephony.PhoneNotifier;
import com.android.internal.telephony.TelephonyComponentFactory;
import com.android.internal.telephony.flags.FeatureFlags;

/** Fold the user's vote into the IMS input. The stock phone retains its independent carrier vote. */
public final class DashPhone extends GsmCdmaPhone {
    private boolean imsAllows = true;

    DashPhone(Context context, CommandsInterface ci, PhoneNotifier notifier, int phoneId,
            int phoneType, TelephonyComponentFactory factory, FeatureFlags flags) {
        super(context, ci, notifier, phoneId, phoneType, factory, flags);
        context.registerReceiver(new BroadcastReceiver() {
            @Override public void onReceive(Context ignored, Intent intent) {
                reconcile(null);
            }
        }, new IntentFilter(TelephonyManager.ACTION_DEFAULT_DATA_SUBSCRIPTION_CHANGED),
                null, this, Context.RECEIVER_EXPORTED);
    }

    @Override public void setN1ModeEnabled(boolean enable, Message result) {
        post(() -> {
            imsAllows = enable;
            reconcile(result);
        });
    }

    private void reconcile(Message result) {
        super.setN1ModeEnabled(imsAllows && DashN1.allowed(this, getSubId()), result);
    }

    @Override public void handleMessage(Message message) {
        if (message.what == DashN1.SET_USER_ALLOWANCE) {
            Message reply = (Message) message.obj;
            int subId = message.arg1;
            if (!DashN1.eligible(this, subId)
                    || getContext().getSystemService(TelecomManager.class).isInCall()
                    || Settings.Global.getInt(getContext().getContentResolver(),
                            Settings.Global.AIRPLANE_MODE_ON, 0) != 0) {
                AsyncResult.forMessage(reply, null, new IllegalStateException("Radio unavailable"));
                reply.sendToTarget();
                return;
            }
            DashN1.save(getContext(), subId, message.arg2 != 0);
            reconcile(reply);
            return;
        }
        super.handleMessage(message);
        if (message.what == EVENT_CARRIER_CONFIG_CHANGED || message.what == EVENT_SUBSCRIPTIONS_CHANGED
                || message.what == EVENT_RADIO_AVAILABLE) {
            reconcile(null);
            if (message.what == EVENT_RADIO_AVAILABLE || message.what == EVENT_SUBSCRIPTIONS_CHANGED) {
                isN1ModeEnabled(obtainMessage(EVENT_GET_N1_MODE_ENABLED_DONE));
            }
        }
    }
}

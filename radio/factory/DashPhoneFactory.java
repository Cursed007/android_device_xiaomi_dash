// SPDX-License-Identifier: Apache-2.0
package org.dash.radio;

import android.content.Context;
import com.android.internal.telephony.CommandsInterface;
import com.android.internal.telephony.Phone;
import com.android.internal.telephony.PhoneNotifier;
import com.android.internal.telephony.TelephonyComponentFactory;
import com.android.internal.telephony.flags.FeatureFlags;

public final class DashPhoneFactory extends TelephonyComponentFactory {
    @Override
    public Phone makePhone(Context context, CommandsInterface ci, PhoneNotifier notifier,
            int phoneId, int phoneType, TelephonyComponentFactory factory, FeatureFlags flags) {
        return new DashPhone(context, ci, notifier, phoneId, phoneType, factory, flags);
    }
}

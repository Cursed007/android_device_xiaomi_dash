// SPDX-License-Identifier: Apache-2.0
package org.dash.radio;

import android.content.Context;
import android.os.PersistableBundle;
import android.preference.PreferenceManager;
import android.telephony.CarrierConfigManager;
import android.telephony.SubscriptionManager;
import com.android.internal.telephony.Phone;

final class DashN1 {
    // Private to DashPhone and its in-process provider. Only boot-class-path Message types
    // cross the two framework-created class loaders.
    static final int SET_USER_ALLOWANCE = 0x44415348;

    static boolean hasFactory(Phone phone) {
        return phone.getClass().getName().equals("org.dash.radio.DashPhone");
    }

    static boolean eligible(Phone phone, int subId) {
        return eligible(phone, subId, config(phone, subId));
    }

    private static boolean eligible(Phone phone, int subId, PersistableBundle config) {
        if (!SubscriptionManager.isUsableSubscriptionId(subId) || subId != phone.getSubId()
                || subId != SubscriptionManager.getDefaultDataSubscriptionId()
                || !CarrierConfigManager.isConfigForIdentifiedCarrier(config)
                || !config.getBoolean("carrier_sa_mode_available_bool")) return false;
        int[] modes = config.getIntArray(CarrierConfigManager.KEY_CARRIER_NR_AVAILABILITIES_INT_ARRAY);
        if (modes != null) {
            for (int mode : modes) {
                if (mode == CarrierConfigManager.CARRIER_NR_AVAILABILITY_SA) return true;
            }
        }
        return false;
    }

    static boolean allowed(Phone phone, int subId) {
        PersistableBundle config = config(phone, subId);
        if (!eligible(phone, subId, config)) return true;
        return PreferenceManager.getDefaultSharedPreferences(phone.getContext()).getBoolean(
                "user_n1_allowed_sub_" + subId, !config.getBoolean("carrier_disable_sa_mode_bool", true));
    }

    static void save(Context phoneContext, int subId, boolean allow) {
        PreferenceManager.getDefaultSharedPreferences(phoneContext).edit()
                .putBoolean("user_n1_allowed_sub_" + subId, allow).apply();
    }

    private static PersistableBundle config(Phone phone, int subId) {
        if (!SubscriptionManager.isUsableSubscriptionId(subId)) return null;
        CarrierConfigManager manager = phone.getContext().getSystemService(CarrierConfigManager.class);
        return manager == null ? null : manager.getConfigForSubId(subId);
    }

    private DashN1() {}
}

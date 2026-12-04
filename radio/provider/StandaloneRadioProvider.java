/*
 * Copyright (C) 2006 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.dash.radio;

import android.Manifest;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.AsyncResult;
import android.os.Binder;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.telephony.CarrierConfigManager;
import android.telephony.SubscriptionManager;
import android.os.PersistableBundle;

import com.android.internal.telephony.GsmCdmaPhone;
import com.android.internal.telephony.Phone;
import com.android.internal.telephony.PhoneFactory;

import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Per-SIM settings and effective radio state for the privileged mobile-network screen. */
public final class StandaloneRadioProvider extends ContentProvider {
    private final Set<Integer> mPending = ConcurrentHashMap.newKeySet();

    @Override public boolean onCreate() { return true; }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        getContext().enforceCallingOrSelfPermission(Manifest.permission.MODIFY_PHONE_STATE,
                "Radio settings require MODIFY_PHONE_STATE");
        boolean write = "setSa".equals(method);
        boolean voice = "readVoNr".equals(method);
        if (!write && !voice && !"readSa".equals(method)) {
            throw new IllegalArgumentException("Unknown radio operation");
        }
        int subId = extras == null ? SubscriptionManager.INVALID_SUBSCRIPTION_ID
                : extras.getInt("subId", SubscriptionManager.INVALID_SUBSCRIPTION_ID);
        if (!SubscriptionManager.isUsableSubscriptionId(subId)
                || (write && !(extras.get("allowed") instanceof Boolean))) return Bundle.EMPTY;
        long token = Binder.clearCallingIdentity();
        try {
            SubscriptionManager subs = getContext().getSystemService(SubscriptionManager.class);
            if (!subs.isActiveSubscriptionId(subId)) return Bundle.EMPTY;
            Phone slot = PhoneFactory.getPhone(SubscriptionManager.getPhoneId(subId));
            if (!(slot instanceof GsmCdmaPhone phone) || phone.getSubId() != subId
                    || Looper.myLooper() == phone.getLooper()) return Bundle.EMPTY;
            if (write && !canChoose(phone, subId)) return Bundle.EMPTY;
            CarrierConfigManager manager = getContext().getSystemService(CarrierConfigManager.class);
            PersistableBundle config = manager == null ? null : manager.getConfigForSubId(subId);
            boolean projected = CarrierConfigManager.isConfigForIdentifiedCarrier(config)
                    && config.containsKey("carrier_sa_mode_available_bool");
            if (voice && (!CarrierConfigManager.isConfigForIdentifiedCarrier(config)
                    || !config.getBoolean(CarrierConfigManager.KEY_VONR_ENABLED_BOOL)
                    || !config.getBoolean(CarrierConfigManager.KEY_VONR_SETTING_VISIBILITY_BOOL))) {
                return Bundle.EMPTY;
            }
            if (!voice && !projected) return Bundle.EMPTY;
            if (write && !mPending.add(phone.getPhoneId())) return Bundle.EMPTY;
            try {
                return request(phone, subId, voice, write, projected, extras.getBoolean("allowed"));
            } finally {
                if (write) mPending.remove(phone.getPhoneId());
            }
        } catch (IllegalStateException e) {
            return Bundle.EMPTY;
        } finally {
            Binder.restoreCallingIdentity(token);
        }
    }

    private static boolean canChoose(Phone phone, int subId) {
        return DashN1.hasFactory(phone) && DashN1.eligible(phone, subId);
    }

    private Bundle request(GsmCdmaPhone phone, int subId, boolean voice, boolean write,
            boolean projected, boolean allowed) {
        CompletableFuture<Bundle> reply = new CompletableFuture<>();
        Handler handler = new Handler(phone.getLooper()) {
            @Override public void handleMessage(Message message) {
                if (reply.isDone()) return;
                if (phone.getSubId() != subId || (write && !canChoose(phone, subId))) {
                    reply.complete(Bundle.EMPTY);
                    return;
                }
                AsyncResult ar = (AsyncResult) message.obj;
                if (message.what == 2) {
                    // Read even after a rejected write. Never infer the state from its return code.
                    phone.isN1ModeEnabled(obtainMessage(3, ar != null && ar.exception == null));
                    return;
                }
                if (message.what == 4 && ar != null && ar.userObj instanceof Boolean voiceEnabled) {
                    Bundle snapshot = new Bundle();
                    snapshot.putBoolean("enabled", voiceEnabled);
                    boolean n1Known = ar.exception == null && ar.result instanceof Boolean;
                    snapshot.putBoolean("n1Known", n1Known);
                    snapshot.putBoolean("changeable", StandaloneVoicePolicy.canChange(
                            n1Known ? (Boolean) ar.result : null, canChoose(phone, subId),
                            DashN1.allowed(phone, subId)));
                    reply.complete(snapshot);
                } else if (ar == null || ar.exception != null || !(ar.result instanceof Boolean enabled)) {
                    reply.complete(Bundle.EMPTY);
                } else if (voice && projected) {
                    // A carrier may hide the SA switch and still expose VoNR on this SIM.
                    phone.isN1ModeEnabled(obtainMessage(4, enabled));
                } else if (write && message.what == 1) {
                    phone.obtainMessage(DashN1.SET_USER_ALLOWANCE, subId, allowed ? 1 : 0,
                            obtainMessage(2)).sendToTarget();
                } else {
                    Bundle result = new Bundle();
                    result.putBoolean("enabled", enabled);
                    if (voice) {
                        result.putBoolean("changeable", true);
                        result.putBoolean("n1Known", true);
                    } else if (canChoose(phone, subId)) {
                        result.putBoolean("allowed", DashN1.allowed(phone, subId));
                    }
                    if (write) result.putBoolean("accepted", Boolean.TRUE.equals(ar.userObj));
                    reply.complete(result);
                }
            }
        };
        handler.post(() -> {
            if (reply.isDone() || phone.getSubId() != subId) {
                reply.complete(Bundle.EMPTY);
            } else if (voice) {
                // Let the RIL attribute this phone-owned request to its named default.
                phone.isVoNrEnabled(handler.obtainMessage(1), null);
            } else {
                phone.isN1ModeEnabled(handler.obtainMessage(1));
            }
        });
        try {
            return reply.get(8, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | TimeoutException e) {
            // Missing state is surfaced as unavailable; a late response cannot start another write.
        } finally {
            reply.cancel(false);
        }
        return Bundle.EMPTY;
    }

    @Override public Cursor query(Uri u, String[] p, String s, String[] a, String o) {
        throw new UnsupportedOperationException();
    }
    @Override public Uri insert(Uri u, ContentValues v) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri u, ContentValues v, String s, String[] a) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri u, String s, String[] a) { throw new UnsupportedOperationException(); }
    @Override public String getType(Uri u) { return null; }
}

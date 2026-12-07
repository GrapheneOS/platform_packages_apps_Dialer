/*
 * Copyright (C) 2026 The Android Open Source Project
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
 * limitations under the License
 */
package com.android.voicemail.impl.sms;

import android.annotation.TargetApi;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build.VERSION_CODES;
import android.os.Bundle;
import android.os.UserManager;
import android.provider.Telephony.Sms.Intents;
import android.support.annotation.Nullable;
import android.telecom.PhoneAccountHandle;
import android.telephony.SmsMessage;
import android.telephony.SubscriptionManager;
import android.telephony.TelephonyManager;
import com.android.voicemail.VisualVoicemailTypeExtensions;
import com.android.voicemail.impl.OmtpVvmCarrierConfigHelper;
import com.android.voicemail.impl.VvmLog;
import com.android.voicemail.impl.settings.VisualVoicemailSettingsUtil;
import com.android.voicemail.impl.sync.SyncTask;
import com.android.voicemail.impl.sync.VvmAccountManager;
import java.util.Map;

/**
 * Receives the data SMS AT&T's visual voicemail service sends to port 5499.
 *
 * <p>These messages do not start with a client prefix, so the platform's visual voicemail SMS
 * filter does not deliver them to {@link com.android.voicemail.impl.OmtpService}. They arrive as
 * ordinary data SMS instead, which is why this receiver and the RECEIVE_SMS permission exist. The
 * manifest limits it to port 5499, and everything is ignored unless the receiving SIM is
 * configured for {@link VisualVoicemailTypeExtensions#VVM_TYPE_ADVVM}.
 *
 * <p>Anyone can send such a message, so one is acted on only if it names the receiving line's own
 * number (see {@link AdvvmMessage#isForLine}).
 *
 * <p>A message with a password is the answer to a provisioning request. It is handed on in the
 * form of an OMTP STATUS message to a waiting {@link StatusSmsFetcher}, and to nothing else:
 * credentials are taken only while this device is waiting for the answer to its own request. One
 * that arrives unasked is dropped. If another client on the line had the password replaced, the
 * next login fails and {@link com.android.voicemail.impl.protocol.AdvvmProtocol} asks for a new
 * one. A message without a password means the mailbox changed.
 */
@TargetApi(VERSION_CODES.O)
@SuppressWarnings({"missingpermission"})
public class AdvvmSmsReceiver extends BroadcastReceiver {

  private static final String TAG = "AdvvmSmsReceiver";

  /** In-app broadcast carrying a provisioning answer to {@link StatusSmsFetcher}. */
  static final String ACTION_STATUS_RECEIVED =
      "com.android.voicemail.impl.sms.ADVVM_STATUS_RECEIVED";

  static final String EXTRA_PHONE_ACCOUNT_HANDLE = "extra_phone_account_handle";

  /** The fields of an OMTP STATUS message, keyed as in OmtpConstants. */
  static final String EXTRA_STATUS_DATA = "extra_status_data";

  @Override
  public void onReceive(Context context, Intent intent) {
    if (!Intents.DATA_SMS_RECEIVED_ACTION.equals(intent.getAction())) {
      return;
    }
    if (!context.getSystemService(UserManager.class).isUserUnlocked()) {
      VvmLog.i(TAG, "data SMS received on locked device, ignoring");
      return;
    }
    PhoneAccountHandle phone = getPhoneAccountHandle(context, intent);
    if (phone == null) {
      VvmLog.i(TAG, "data SMS received for unknown phone account, ignoring");
      return;
    }
    OmtpVvmCarrierConfigHelper helper = new OmtpVvmCarrierConfigHelper(context, phone);
    if (!helper.isValid()
        || !VisualVoicemailTypeExtensions.VVM_TYPE_ADVVM.equals(helper.getVvmType())) {
      // Some other carrier's use of the port. Not ours to interpret.
      return;
    }
    if (!VisualVoicemailSettingsUtil.isEnabled(context, phone)) {
      VvmLog.i(TAG, "message received for disabled vvm source, ignoring");
      return;
    }

    AdvvmMessage message = AdvvmMessage.parse(getBody(intent));
    if (message == null) {
      VvmLog.w(TAG, "unrecognised message, ignoring");
      return;
    }
    if (!message.isForLine(getLineNumber(context, phone))) {
      VvmLog.w(TAG, "message is not for this line's number, ignoring");
      return;
    }

    if (!message.hasPassword()) {
      if (VvmAccountManager.isAccountActivated(context, phone)) {
        VvmLog.i(TAG, "mailbox change notification, syncing");
        SyncTask.start(context, phone);
      } else {
        VvmLog.i(TAG, "mailbox change notification for non-activated account, ignoring");
      }
      return;
    }

    Map<String, String> fields = message.toStatusFields();
    if (fields == null) {
      VvmLog.e(TAG, "provisioning answer is incomplete or cannot be decoded, ignoring");
      return;
    }
    Bundle data = new Bundle();
    for (Map.Entry<String, String> field : fields.entrySet()) {
      data.putString(field.getKey(), field.getValue());
    }
    VvmLog.i(TAG, "provisioning answer received");

    // Reaches a StatusSmsFetcher if one is waiting. Deliberately not passed to ActivationTask
    // otherwise, unlike an unsolicited OMTP STATUS message: that would let any sender replace the
    // stored credentials, or mark a working account as not provisioned, at any time.
    Intent statusIntent = new Intent(ACTION_STATUS_RECEIVED);
    statusIntent.setPackage(context.getPackageName());
    statusIntent.putExtra(EXTRA_PHONE_ACCOUNT_HANDLE, phone);
    statusIntent.putExtra(EXTRA_STATUS_DATA, data);
    context.sendBroadcast(statusIntent);
  }

  /** The receiving line's own number, or {@code null} if it cannot be read. */
  @Nullable
  private static String getLineNumber(Context context, PhoneAccountHandle phone) {
    TelephonyManager telephonyManager =
        context.getSystemService(TelephonyManager.class).createForPhoneAccountHandle(phone);
    return telephonyManager == null
        ? null
        : AdvvmMessageSender.getNationalNumber(context, telephonyManager);
  }

  @Nullable
  private static PhoneAccountHandle getPhoneAccountHandle(Context context, Intent intent) {
    int subscriptionId =
        intent.getIntExtra(
            SubscriptionManager.EXTRA_SUBSCRIPTION_INDEX,
            SubscriptionManager.INVALID_SUBSCRIPTION_ID);
    if (!SubscriptionManager.isValidSubscriptionId(subscriptionId)) {
      return null;
    }
    TelephonyManager telephonyManager =
        context.getSystemService(TelephonyManager.class).createForSubscriptionId(subscriptionId);
    return telephonyManager == null ? null : telephonyManager.getPhoneAccountHandle();
  }

  /** The text of the message, or {@code null} if any part of it has no text. */
  @Nullable
  private static String getBody(Intent intent) {
    SmsMessage[] parts = Intents.getMessagesFromIntent(intent);
    if (parts == null || parts.length == 0) {
      return null;
    }
    StringBuilder body = new StringBuilder();
    for (SmsMessage part : parts) {
      String text = part == null ? null : part.getMessageBody();
      if (text == null) {
        return null;
      }
      body.append(text);
    }
    return body.toString();
  }
}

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

import android.Manifest;
import android.annotation.TargetApi;
import android.app.PendingIntent;
import android.app.PendingIntent.CanceledException;
import android.content.Context;
import android.content.pm.PackageManager;
import android.content.pm.PackageManager.NameNotFoundException;
import android.os.Build;
import android.os.Build.VERSION_CODES;
import android.support.annotation.Nullable;
import android.telecom.PhoneAccountHandle;
import android.telephony.SmsManager;
import android.telephony.SubscriptionManager;
import android.telephony.TelephonyManager;
import android.text.TextUtils;
import com.android.voicemail.impl.VvmLog;

/**
 * Sends the provisioning request of AT&T's visual voicemail service.
 *
 * <p>The request is a text SMS, where the angle brackets are placeholders and the number is the
 * line's own, as ten digits:
 *
 * <pre>{@code GET?c=ATTV:<device>/<OS version>:<client version>&v=1.0&l=<number>&AD}</pre>
 *
 * <p>The answer is a data SMS handled by {@link AdvvmSmsReceiver}. Every request makes the server
 * issue a new IMAP password. There is no deactivation message and no separate status request, so
 * those two methods are left empty.
 */
@TargetApi(VERSION_CODES.O)
@SuppressWarnings({"missingpermission"})
public class AdvvmMessageSender extends OmtpMessageSender {

  private static final String TAG = "AdvvmMessageSender";

  private static final int NATIONAL_NUMBER_LENGTH = 10;

  public AdvvmMessageSender(
      Context context,
      PhoneAccountHandle phoneAccountHandle,
      short applicationPort,
      String destinationNumber) {
    super(context, phoneAccountHandle, applicationPort, destinationNumber);
  }

  @Override
  public void requestVvmActivation(@Nullable PendingIntent sentIntent) {
    if (context.checkSelfPermission(Manifest.permission.RECEIVE_SMS)
        != PackageManager.PERMISSION_GRANTED) {
      // The answer could not be received. Each request also replaces the password, which would
      // break any other client on the line for nothing.
      VvmLog.e(TAG, "cannot request provisioning: RECEIVE_SMS is not granted");
      reportNotSent(sentIntent);
      return;
    }
    TelephonyManager telephonyManager =
        context
            .getSystemService(TelephonyManager.class)
            .createForPhoneAccountHandle(phoneAccountHandle);
    String number = telephonyManager == null ? null : getNationalNumber(context, telephonyManager);
    if (number == null) {
      VvmLog.e(TAG, "cannot request provisioning: the line's number is not known");
      reportNotSent(sentIntent);
      return;
    }

    String text =
        "GET?c=ATTV:"
            + sanitize(Build.MODEL)
            + "/"
            + sanitize(Build.VERSION.RELEASE)
            + ":"
            + sanitize(getClientVersion())
            + "&v=1.0&l="
            + number
            + "&AD";
    // Not sent through sendSms(), which logs the text. This one contains the line's number.
    VvmLog.i(TAG, "sending provisioning request to " + destinationNumber + ":" + applicationPort);
    telephonyManager.sendVisualVoicemailSms(destinationNumber, applicationPort, text, sentIntent);
  }

  /** The line's number as ten digits without the US country code, or {@code null}. */
  @Nullable
  static String getNationalNumber(Context context, TelephonyManager telephonyManager) {
    String number = null;
    SubscriptionManager subscriptionManager = context.getSystemService(SubscriptionManager.class);
    if (subscriptionManager != null) {
      number = subscriptionManager.getPhoneNumber(telephonyManager.getSubscriptionId());
    }
    if (TextUtils.isEmpty(number)) {
      number = telephonyManager.getLine1Number();
    }
    if (number == null) {
      return null;
    }
    StringBuilder digits = new StringBuilder();
    for (int i = 0; i < number.length(); i++) {
      char c = number.charAt(i);
      if (c >= '0' && c <= '9') {
        digits.append(c);
      }
    }
    if (digits.length() == NATIONAL_NUMBER_LENGTH + 1 && digits.charAt(0) == '1') {
      digits.deleteCharAt(0);
    }
    return digits.length() == NATIONAL_NUMBER_LENGTH ? digits.toString() : null;
  }

  private String getClientVersion() {
    try {
      String version =
          context.getPackageManager().getPackageInfo(context.getPackageName(), 0).versionName;
      return version == null ? "" : version;
    } catch (NameNotFoundException e) {
      return "";
    }
  }

  /** Keeps a value from breaking the request's syntax. An empty result becomes "0". */
  private static String sanitize(@Nullable String value) {
    StringBuilder result = new StringBuilder();
    if (value != null) {
      for (int i = 0; i < value.length(); i++) {
        char c = value.charAt(i);
        boolean allowed =
            (c >= 'a' && c <= 'z')
                || (c >= 'A' && c <= 'Z')
                || (c >= '0' && c <= '9')
                || c == ' '
                || c == '.'
                || c == '-'
                || c == '_';
        if (allowed) {
          result.append(c);
        }
      }
    }
    return result.length() == 0 ? "0" : result.toString();
  }

  /**
   * Tells the waiting {@link StatusSmsFetcher} that no request went out, so that activation fails
   * at once and does not wait for an answer that cannot come.
   */
  private static void reportNotSent(@Nullable PendingIntent sentIntent) {
    if (sentIntent == null) {
      return;
    }
    try {
      sentIntent.send(SmsManager.RESULT_ERROR_GENERIC_FAILURE);
    } catch (CanceledException e) {
      VvmLog.w(TAG, "sent intent already cancelled");
    }
  }
}

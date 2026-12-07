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
package com.android.voicemail.impl.protocol;

import android.annotation.TargetApi;
import android.content.Context;
import android.os.Build.VERSION_CODES;
import android.telecom.PhoneAccountHandle;
import com.android.voicemail.impl.ActivationTask;
import com.android.voicemail.impl.OmtpEvents;
import com.android.voicemail.impl.OmtpVvmCarrierConfigHelper;
import com.android.voicemail.impl.VisualVoicemailPreferences;
import com.android.voicemail.impl.VoicemailStatus;
import com.android.voicemail.impl.VvmLog;
import com.android.voicemail.impl.sms.AdvvmMessageSender;
import com.android.voicemail.impl.sms.OmtpMessageSender;
import com.android.voicemail.impl.sync.VvmAccountManager;
import java.util.concurrent.TimeUnit;

/**
 * AT&T's visual voicemail service, as observed in 2026.
 *
 * <p>Provisioning is not OMTP. The client sends a {@code GET?} text SMS ({@link
 * AdvvmMessageSender}) and the server answers with a data SMS on port 5499 that names an IMAP
 * server and carries credentials for it. {@link com.android.voicemail.impl.sms.AdvvmSmsReceiver}
 * turns that answer into the fields of an OMTP STATUS message, after which activation and sync are
 * the common code. A message of the same format without a password announces a mailbox change.
 *
 * <p>The IMAP server takes TLS from the first byte and a plain LOGIN. Each provisioning request
 * issues a new password, so nothing here asks more often than it has to.
 */
@TargetApi(VERSION_CODES.O)
public class AdvvmProtocol extends VisualVoicemailProtocol {

  private static final String TAG = "AdvvmProtocol";

  /** The server's From addresses have the form {@code VOICE=<number>@<domain>}. */
  private static final String SENDER_PREFIX = "VOICE=";

  private static final String PREF_LAST_CREDENTIAL_REFRESH_MILLIS =
      "advvm_last_credential_refresh_millis";

  private static final long MIN_CREDENTIAL_REFRESH_INTERVAL_MILLIS = TimeUnit.HOURS.toMillis(24);

  @Override
  public OmtpMessageSender createMessageSender(
      Context context,
      PhoneAccountHandle phoneAccountHandle,
      short applicationPort,
      String destinationNumber) {
    return new AdvvmMessageSender(context, phoneAccountHandle, applicationPort, destinationNumber);
  }

  @Override
  public boolean usesImplicitTls() {
    return true;
  }

  /** The only request there is issues a new password, so it is not used as a status check. */
  @Override
  public boolean supportsStatusCheck() {
    return false;
  }

  @Override
  public String translateSender(String sender) {
    return sender.startsWith(SENDER_PREFIX) ? sender.substring(SENDER_PREFIX.length()) : sender;
  }

  /**
   * The mailbox PIN is not the IMAP password here, and whether this server takes the OMTP command
   * for changing it has not been established.
   */
  @Override
  public boolean supportsPinChange() {
    return false;
  }

  @Override
  public void handleEvent(
      Context context,
      OmtpVvmCarrierConfigHelper config,
      VoicemailStatus.Editor status,
      OmtpEvents event) {
    super.handleEvent(context, config, status, event);
    if (event == OmtpEvents.DATA_BAD_IMAP_CREDENTIAL) {
      maybeRefreshCredentials(context, config.getPhoneAccountHandle());
    }
  }

  /**
   * Asks for a new password after the server refused the stored one, for instance because another
   * client on the line asked for one while this device could not receive SMS.
   *
   * <p>Limited to once a day. A new password leads straight to a new login, so without a limit a
   * login that keeps failing would loop, sending an SMS and a rejected login each time round.
   * Within the limit the account is left as it is, showing the configuration error.
   */
  private static void maybeRefreshCredentials(
      Context context, PhoneAccountHandle phoneAccountHandle) {
    if (phoneAccountHandle == null) {
      return;
    }
    VisualVoicemailPreferences preferences =
        new VisualVoicemailPreferences(context, phoneAccountHandle);
    long now = System.currentTimeMillis();
    long last = preferences.getLong(PREF_LAST_CREDENTIAL_REFRESH_MILLIS, 0);
    if (last <= now && now - last < MIN_CREDENTIAL_REFRESH_INTERVAL_MILLIS) {
      VvmLog.w(TAG, "credentials rejected again within a day, not requesting new ones");
      return;
    }
    VvmLog.i(TAG, "credentials rejected, requesting new ones");
    preferences.edit().putLong(PREF_LAST_CREDENTIAL_REFRESH_MILLIS, now).apply();
    // Activation only sends a request for an account that is not activated.
    VvmAccountManager.removeAccount(context, phoneAccountHandle);
    ActivationTask.start(context, phoneAccountHandle, null);
  }
}

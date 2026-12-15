package com.android.dialer.integration.connection;

import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.telecom.PhoneAccount;
import android.telecom.PhoneAccountHandle;
import android.telecom.TelecomManager;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * Shell-driven command receiver for the integration test connection service.
 *
 * <p>The receiver is guarded by android.permission.DUMP because the instrumentation sends commands
 * through adb shell. That keeps incoming call creation under the helper APK UID, matching Telecom's
 * ownership checks instead of bypassing them from the Dialer test process.
 */
public final class DialerIntegrationConnectionReceiver extends BroadcastReceiver {
  public static final String ACTION_REGISTER = "com.android.dialer.integration.connection.REGISTER";
  public static final String ACTION_ADD_INCOMING_CALL =
      "com.android.dialer.integration.connection.ADD_INCOMING_CALL";
  public static final String ACTION_UPDATE_CALLER_DISPLAY_NAME =
      "com.android.dialer.integration.connection.UPDATE_CALLER_DISPLAY_NAME";
  public static final String ACTION_UPDATE_ADDRESS_PRESENTATION =
      "com.android.dialer.integration.connection.UPDATE_ADDRESS_PRESENTATION";
  public static final String EXTRA_ACCOUNT_ID = "account_id";
  public static final String EXTRA_NUMBER = "number";
  public static final String EXTRA_PRESENTATION = "presentation";
  public static final String EXTRA_CALLER_DISPLAY_NAME = "caller_display_name";

  @Override
  public void onReceive(Context context, Intent intent) {
    String action = intent.getAction();
    if (ACTION_REGISTER.equals(action)) {
      registerPhoneAccount(context, intent.getStringExtra(EXTRA_ACCOUNT_ID));
    } else if (ACTION_ADD_INCOMING_CALL.equals(action)) {
      addIncomingCall(
          context,
          intent.getStringExtra(EXTRA_ACCOUNT_ID),
          intent.getStringExtra(EXTRA_NUMBER),
          intent.getIntExtra(EXTRA_PRESENTATION, TelecomManager.PRESENTATION_ALLOWED),
          decodeCallerDisplayName(intent));
    } else if (ACTION_UPDATE_CALLER_DISPLAY_NAME.equals(action)) {
      MockDialerConnectionService.updateCallDisplayName(
          intent.getStringExtra(EXTRA_NUMBER), decodeCallerDisplayName(intent));
    } else if (ACTION_UPDATE_ADDRESS_PRESENTATION.equals(action)) {
      MockDialerConnectionService.updateCallAddressPresentation(
          intent.getStringExtra(EXTRA_NUMBER),
          intent.getIntExtra(EXTRA_PRESENTATION, TelecomManager.PRESENTATION_ALLOWED));
    }
  }

  private static String decodeCallerDisplayName(Intent intent) {
    String encoded = intent.getStringExtra(EXTRA_CALLER_DISPLAY_NAME);
    return encoded == null
        ? null
        : new String(
            Base64.getUrlDecoder().decode(encoded.substring("b64:".length())),
            StandardCharsets.UTF_8);
  }

  private static void registerPhoneAccount(Context context, String accountId) {
    TelecomManager telecomManager = context.getSystemService(TelecomManager.class);
    if (telecomManager == null) {
      return;
    }
    PhoneAccountHandle handle = phoneAccountHandle(context, accountId);
    telecomManager.registerPhoneAccount(
        PhoneAccount.builder(handle, "Dialer integration")
            .setCapabilities(PhoneAccount.CAPABILITY_CALL_PROVIDER)
            .addSupportedUriScheme(PhoneAccount.SCHEME_TEL)
            .build());
  }

  private static void addIncomingCall(
      Context context,
      String accountId,
      String number,
      int presentation,
      String callerDisplayName) {
    TelecomManager telecomManager = context.getSystemService(TelecomManager.class);
    if (telecomManager == null) {
      return;
    }
    Bundle extras = new Bundle();
    if (number != null) {
      extras.putParcelable(
          TelecomManager.EXTRA_INCOMING_CALL_ADDRESS,
          Uri.fromParts(PhoneAccount.SCHEME_TEL, number, null));
    }
    extras.putInt(MockDialerConnectionService.EXTRA_ADDRESS_PRESENTATION, presentation);
    extras.putString(MockDialerConnectionService.EXTRA_CALLER_DISPLAY_NAME, callerDisplayName);
    telecomManager.addNewIncomingCall(phoneAccountHandle(context, accountId), extras);
  }

  private static PhoneAccountHandle phoneAccountHandle(Context context, String accountId) {
    return new PhoneAccountHandle(
        new ComponentName(context, MockDialerConnectionService.class), accountId);
  }
}

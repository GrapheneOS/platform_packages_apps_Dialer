package com.android.dialer.integration;

import static org.junit.Assume.assumeTrue;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationManager;
import android.service.notification.StatusBarNotification;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.android.dialer.R;
import com.android.dialer.notification.NotificationChannelId;
import com.android.incallui.InCallPresenter;
import com.android.incallui.call.state.DialerCallState;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Notification integration coverage for automatic call recording state. */
@RunWith(AndroidJUnit4.class)
public final class AutoCallRecordingNotificationIntegrationTest
    extends AutoCallRecordingIntegrationTestBase {

  @Test
  public void incomingCallNotificationShowsAutomaticRecordingText() throws Exception {
    assumeTrue(isUserUnlocked());
    grantTargetPermission(Manifest.permission.RECORD_AUDIO);
    grantTargetPermission(Manifest.permission.READ_CONTACTS);
    assumeTrue(numberIsNotInContacts(TEST_NUMBER));
    seedAutomaticRecordingPreferences();

    addIncomingCall(TEST_NUMBER);

    waitForCallNotificationVerificationText(
        targetContext.getString(R.string.auto_call_recording_will_start_message));
  }

  @Test
  public void incomingCallWithoutAutomaticRuleShowsNoAutomaticRecordingText() throws Exception {
    assumeTrue(isUserUnlocked());
    grantTargetPermission(Manifest.permission.RECORD_AUDIO);
    grantTargetPermission(Manifest.permission.READ_CONTACTS);
    seedRecordingSwitchPreferencesWithoutAutomaticRules();

    addIncomingCall(TEST_NUMBER);

    waitForCallNotification();
    assertRecentCallNotificationsDoNotShowText(
        targetContext.getString(R.string.auto_call_recording_will_start_message));
  }

  @Test
  public void notificationAnswerActionAnswersIncomingCall() throws Exception {
    assumeTrue(isUserUnlocked());

    addIncomingCall(TEST_NUMBER);
    waitForIncomingCall(TEST_NUMBER);
    waitForCallNotification();

    sendIncomingCallAnswerNotificationAction();

    waitForCallWithNumberAndState(TEST_NUMBER, DialerCallState.ACTIVE);
  }

  @Test
  public void waitingCallReplacesOngoingNotificationWhenUiIsHidden() throws Exception {
    assumeTrue(isUserUnlocked());

    addIncomingCall(TEST_NUMBER);
    answerIncomingCall();
    // Both calls use the same notification ID. Wait for the first incoming alert to go away.
    waitForCallNotification(
        NotificationChannelId.ONGOING_CALL, Notification.CallStyle.CALL_TYPE_ONGOING);

    shell("input keyevent KEYCODE_HOME");
    AtomicBoolean uiShowing = new AtomicBoolean();
    waitUntil(
        "in-call UI to be hidden",
        () -> {
          instrumentation.runOnMainSync(
              () -> uiShowing.set(InCallPresenter.getInstance().isShowingInCallUi()));
          return !uiShowing.get();
        });

    addIncomingCall(SECOND_TEST_NUMBER);
    waitForIncomingCall(SECOND_TEST_NUMBER);
    waitForCallNotification(
        NotificationChannelId.INCOMING_CALL, Notification.CallStyle.CALL_TYPE_INCOMING);
    sendIncomingCallAnswerNotificationAction();

    waitForCallWithNumberAndState(TEST_NUMBER, DialerCallState.ONHOLD);
    waitForCallWithNumberAndState(SECOND_TEST_NUMBER, DialerCallState.ACTIVE);
  }

  private void waitForCallNotification(String channelId, int callType) throws Exception {
    NotificationManager manager = targetContext.getSystemService(NotificationManager.class);
    waitUntil(
        "call notification on " + channelId,
        () -> {
          for (StatusBarNotification entry : manager.getActiveNotifications()) {
            Notification notification = entry.getNotification();
            if (channelId.equals(notification.getChannelId())
                && notification.extras.getInt(Notification.EXTRA_CALL_TYPE) == callType) {
              return true;
            }
          }
          return false;
        });
  }
}

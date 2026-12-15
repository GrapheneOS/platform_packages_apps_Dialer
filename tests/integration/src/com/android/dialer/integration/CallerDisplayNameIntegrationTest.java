package com.android.dialer.integration;

import static com.google.common.truth.Truth.assertThat;
import static com.google.common.truth.Truth.assertWithMessage;
import static org.junit.Assume.assumeTrue;

import android.Manifest;
import android.app.KeyguardManager;
import android.telecom.TelecomManager;
import android.text.BidiFormatter;
import android.text.TextDirectionHeuristics;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.uiautomator.By;
import androidx.test.uiautomator.BySelector;
import androidx.test.uiautomator.UiDevice;
import androidx.test.uiautomator.UiObject2;
import androidx.test.uiautomator.Until;
import com.android.dialer.phonenumberutil.PhoneNumberHelper;
import com.android.incallui.ContactInfoCache;
import com.android.incallui.ContactInfoCache.ContactCacheEntry;
import com.android.incallui.ContactInfoCache.ContactInfoCacheCallback;
import com.android.incallui.call.DialerCall;
import com.android.incallui.call.state.DialerCallState;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Integration coverage for network-provided caller display names.
 *
 * <p>Telecom exposes the carrier's caller name as the call's caller display name. Dialer uses the
 * latest value as a fallback when no contact name is available.
 */
@RunWith(AndroidJUnit4.class)
public final class CallerDisplayNameIntegrationTest extends AutoCallRecordingIntegrationTestBase {

  private static final String CARRIER_DISPLAY_NAME = "Spam likely";
  private static final String UPDATED_CARRIER_DISPLAY_NAME = "Opérateur's update";
  private static final String LOCAL_CONTACT_NAME = "Local contact";
  private static final long DISPLAY_NAME_STABILITY_MILLIS = 1000;

  private UiDevice device;

  @Before
  public void setUpUiDevice() throws Exception {
    assumeTrue(isUserUnlocked());
    device = UiDevice.getInstance(instrumentation);
    device.wakeUp();
    KeyguardManager keyguardManager = targetContext.getSystemService(KeyguardManager.class);
    assumeTrue(keyguardManager == null || !keyguardManager.isKeyguardLocked());
  }

  @Test
  public void carrierDisplayNameSurvivesLookupAndUpdatesWhileRinging() throws Exception {
    grantTargetPermission(Manifest.permission.READ_CONTACTS);
    assumeTrue(numberIsNotInContacts(TEST_NUMBER));

    addIncomingCall(TEST_NUMBER, CARRIER_DISPLAY_NAME);
    DialerCall call = waitForIncomingCall(TEST_NUMBER);
    waitForCarrierDisplayName(call, CARRIER_DISPLAY_NAME);

    ContactCacheEntry entry = waitForContactLookup(call);
    assertThat(entry.namePrimary).isEqualTo(CARRIER_DISPLAY_NAME);
    assertThat(entry.number).isNotEmpty();
    String displayedNumber =
        BidiFormatter.getInstance().unicodeWrap(entry.number, TextDirectionHeuristics.LTR);

    waitForIncomingCallNotificationTitle(CARRIER_DISPLAY_NAME);
    showInCallScreen();
    waitForContactName(CARRIER_DISPLAY_NAME);
    assertDisplayNameStays(CARRIER_DISPLAY_NAME);

    // Let Telecom's details callbacks update the UI and notification without another test lookup.
    updateCallDisplayName(TEST_NUMBER, UPDATED_CARRIER_DISPLAY_NAME);
    waitForCarrierDisplayName(call, UPDATED_CARRIER_DISPLAY_NAME);
    waitForContactName(UPDATED_CARRIER_DISPLAY_NAME);
    waitForIncomingCallNotificationTitle(UPDATED_CARRIER_DISPLAY_NAME);

    updateCallDisplayName(TEST_NUMBER, null);
    waitForCarrierDisplayName(call, null);
    waitForContactName(displayedNumber);
    waitForIncomingCallNotificationTitle(displayedNumber);
    assertDisplayNameStays(displayedNumber);
  }

  @Test
  public void localContactNameTakesPrecedenceOverCarrierDisplayName() throws Exception {
    grantTargetPermission(Manifest.permission.READ_CONTACTS);
    grantTargetPermission(Manifest.permission.WRITE_CONTACTS);
    insertLocalContact(LOCAL_CONTACT_NAME, TEST_NUMBER);

    addIncomingCall(TEST_NUMBER, CARRIER_DISPLAY_NAME);
    DialerCall call = waitForIncomingCall(TEST_NUMBER);
    waitForCarrierDisplayName(call, CARRIER_DISPLAY_NAME);

    ContactCacheEntry entry = waitForContactLookup(call);
    assertThat(entry.namePrimary).isEqualTo(LOCAL_CONTACT_NAME);

    showInCallScreen();
    waitForContactName(LOCAL_CONTACT_NAME);
    waitForIncomingCallNotificationTitle(LOCAL_CONTACT_NAME);
    updateCallDisplayName(TEST_NUMBER, UPDATED_CARRIER_DISPLAY_NAME);
    waitForCarrierDisplayName(call, UPDATED_CARRIER_DISPLAY_NAME);
    assertDisplayNameStays(LOCAL_CONTACT_NAME);
  }

  @Test
  public void restrictedWhileRingingReplacesCachedContactName() throws Exception {
    grantTargetPermission(Manifest.permission.READ_CONTACTS);
    grantTargetPermission(Manifest.permission.WRITE_CONTACTS);
    insertLocalContact(LOCAL_CONTACT_NAME, TEST_NUMBER);

    addIncomingCall(TEST_NUMBER, CARRIER_DISPLAY_NAME);
    DialerCall call = waitForIncomingCall(TEST_NUMBER);
    assertThat(waitForContactLookup(call).namePrimary).isEqualTo(LOCAL_CONTACT_NAME);
    showInCallScreen();
    waitForContactName(LOCAL_CONTACT_NAME);
    waitForIncomingCallNotificationTitle(LOCAL_CONTACT_NAME);

    updateCallAddressPresentation(TEST_NUMBER, TelecomManager.PRESENTATION_RESTRICTED);
    String privateName = PhoneNumberHelper.getDisplayNameForRestrictedNumber(targetContext);
    waitForIncomingCallNotificationTitle(privateName);
    waitForContactName(privateName);
    assertDisplayNameStays(privateName);

    ContactCacheEntry restrictedEntry = waitForContactLookup(call);
    assertThat(restrictedEntry.namePrimary).isEqualTo(privateName);
    assertThat(restrictedEntry.number).isNull();
    assertThat(restrictedEntry.lookupUri).isNull();
    assertThat(restrictedEntry.photo).isNull();
  }

  @Test
  public void heldCallBannerRefreshesWhenCarrierNameChangesOrIsWithdrawn() throws Exception {
    grantTargetPermission(Manifest.permission.READ_CONTACTS);
    assumeTrue(numberIsNotInContacts(TEST_NUMBER));

    addIncomingCall(TEST_NUMBER, CARRIER_DISPLAY_NAME);
    DialerCall heldCall = waitForIncomingCall(TEST_NUMBER);
    ContactCacheEntry entry = waitForContactLookup(heldCall);
    assertThat(entry.number).isNotEmpty();
    String displayedNumber =
        BidiFormatter.getInstance().unicodeWrap(entry.number, TextDirectionHeuristics.LTR);
    answerIncomingCall();

    addIncomingCall(SECOND_TEST_NUMBER);
    waitForIncomingCall(SECOND_TEST_NUMBER);
    answerIncomingCall();
    waitForCallWithNumberAndState(TEST_NUMBER, DialerCallState.ONHOLD);
    showInCallScreen();
    waitForHeldCallName(CARRIER_DISPLAY_NAME);

    updateCallDisplayName(TEST_NUMBER, UPDATED_CARRIER_DISPLAY_NAME);
    waitForCarrierDisplayName(heldCall, UPDATED_CARRIER_DISPLAY_NAME);
    waitForHeldCallName(UPDATED_CARRIER_DISPLAY_NAME);

    updateCallDisplayName(TEST_NUMBER, null);
    waitForCarrierDisplayName(heldCall, null);
    waitForHeldCallName(displayedNumber);
  }

  private void waitForCarrierDisplayName(DialerCall call, String expectedName) throws Exception {
    AtomicBoolean matches = new AtomicBoolean();
    waitUntil(
        "carrier display name to reach Dialer: " + expectedName,
        () -> {
          instrumentation.runOnMainSync(
              () -> matches.set(Objects.equals(expectedName, call.getCnapName())));
          return matches.get();
        });
  }

  private ContactCacheEntry waitForContactLookup(DialerCall call) throws Exception {
    AtomicReference<ContactCacheEntry> result = new AtomicReference<>();
    instrumentation.runOnMainSync(() ->
        ContactInfoCache.getInstance(targetContext)
            .findInfo(
                call,
                true /* isIncoming */,
                new ContactInfoCacheCallback() {
                  @Override
                  public void onContactInfoComplete(String callId, ContactCacheEntry entry) {
                    if (!entry.hasPendingContactLookup()) {
                      result.set(entry);
                    }
                  }

                  @Override
                  public void onImageLoadComplete(String callId, ContactCacheEntry entry) {}
                }));
    waitUntil("contact lookup to complete", () -> result.get() != null);
    return result.get();
  }

  private void waitForContactName(String expectedName) {
    UiObject2 contactName =
        device.wait(Until.findObject(contactNameSelector(expectedName)), TIMEOUT_MILLIS);
    assertThat(contactName).isNotNull();
  }

  private void waitForHeldCallName(String expectedName) {
    UiObject2 contactName =
        device.wait(
            Until.findObject(
                By.res(targetContext.getPackageName(), "hold_contact_name").text(expectedName)),
            TIMEOUT_MILLIS);
    assertWithMessage("Held call banner should show %s", expectedName)
        .that(contactName)
        .isNotNull();
  }

  private void assertDisplayNameStays(String expectedName) throws Exception {
    long deadlineMillis = System.currentTimeMillis() + DISPLAY_NAME_STABILITY_MILLIS;
    while (System.currentTimeMillis() < deadlineMillis) {
      assertWithMessage("Incoming call notification should keep the expected title")
          .that(incomingCallNotificationTitles())
          .contains(expectedName);
      UiObject2 contactName = device.findObject(contactNameSelector(expectedName));
      assertWithMessage("In-call screen should keep the expected contact name")
          .that(contactName)
          .isNotNull();
      Thread.sleep(50);
    }
  }

  private BySelector contactNameSelector(String expectedName) {
    return By.pkg(targetContext.getPackageName())
        .res(targetContext.getPackageName(), "contactgrid_contact_name")
        .text(expectedName);
  }
}

package com.android.incallui;

import static com.google.common.truth.Truth.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import android.app.Instrumentation;
import android.content.Context;
import android.telecom.TelecomManager;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.android.dialer.logging.ContactLookupResult;
import com.android.dialer.phonenumberutil.PhoneNumberHelper;
import com.android.incallui.ContactInfoCache.ContactCacheEntry;
import com.android.incallui.ContactInfoCache.ContactInfoCacheCallback;
import com.android.incallui.call.DialerCall;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public final class ContactInfoCacheTest {

  @Test
  public void localContactFallbackPopulatesMissingNormalizedNumber() {
    CallerInfo callerInfo = new CallerInfo();
    callerInfo.phoneNumber = "+1 (650) 253-0000";
    ContactInfoCache.ContactCacheEntry cacheEntry = new ContactInfoCache.ContactCacheEntry();
    cacheEntry.contactLookupResult = ContactLookupResult.Type.LOCAL_CONTACT;

    ContactInfoCache.populateNormalizedNumber(
        InstrumentationRegistry.getInstrumentation().getTargetContext(), callerInfo, cacheEntry);

    assertThat(cacheEntry.normalizedNumber).isEqualTo("+16502530000");
  }

  @Test
  public void presentationChangeWithSameNumberReplacesEntryBeforeLookupCompletes() {
    Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
    Context context = instrumentation.getTargetContext();
    DialerCall call = mockCall("+12025550100");
    AtomicReference<ContactCacheEntry> result = new AtomicReference<>();
    ContactInfoCacheCallback callback = recordingCallback(result);
    instrumentation.runOnMainSync(
        () -> {
          ContactInfoCache cache = ContactInfoCache.getInstance(context);
          try {
            cache.findInfo(call, true, callback);
            assertThat(result.get().namePrimary).isEqualTo("Carrier name");

            result.set(null);
            when(call.getNumberPresentation()).thenReturn(TelecomManager.PRESENTATION_RESTRICTED);
            cache.findInfo(call, true, callback);
            ContactCacheEntry entry = result.get();
            assertThat(entry).isNotNull();
            assertThat(entry.namePrimary)
                .isEqualTo(PhoneNumberHelper.getDisplayNameForRestrictedNumber(context));
            assertThat(entry.number).isNull();
            assertThat(entry.hasPendingContactLookup()).isFalse();
          } finally {
            cache.clearCache();
          }
        });
  }

  @Test
  public void hiddenNetworkNumbersKeepTheirLabelsAfterCarrierNameUpdates() {
    Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
    Context context = instrumentation.getTargetContext();
    DialerCall call = mockCall("PRIVATE");
    AtomicReference<ContactCacheEntry> result = new AtomicReference<>();
    ContactInfoCacheCallback callback = recordingCallback(result);
    instrumentation.runOnMainSync(
        () -> {
          ContactInfoCache cache = ContactInfoCache.getInstance(context);
          try {
            String privateName = PhoneNumberHelper.getDisplayNameForRestrictedNumber(context);
            assertThat(ContactInfoCache.buildCacheEntryFromCall(context, call).namePrimary)
                .isEqualTo(privateName);
            cache.findInfo(call, true, callback);
            assertThat(result.get().namePrimary).isEqualTo(privateName);

            when(call.getCnapName()).thenReturn("Updated name");
            cache.findInfo(call, true, callback);
            assertThat(result.get().namePrimary).isEqualTo(privateName);

            when(call.getNumber()).thenReturn("UNAVAILABLE");
            cache.findInfo(call, true, callback);
            assertThat(result.get().namePrimary).isEqualTo(context.getString(R.string.unknown));
            assertThat(result.get().number).isNull();
          } finally {
            cache.clearCache();
          }
        });
  }

  private static DialerCall mockCall(String number) {
    DialerCall call = mock(DialerCall.class);
    when(call.getId()).thenReturn("contactInfoCacheTest");
    when(call.getNumber()).thenReturn(number);
    when(call.getNumberPresentation()).thenReturn(TelecomManager.PRESENTATION_ALLOWED);
    when(call.getCnapNamePresentation()).thenReturn(TelecomManager.PRESENTATION_ALLOWED);
    when(call.getCnapName()).thenReturn("Carrier name");
    return call;
  }

  private static ContactInfoCacheCallback recordingCallback(
      AtomicReference<ContactCacheEntry> result) {
    return new ContactInfoCacheCallback() {
      @Override
      public void onContactInfoComplete(String callId, ContactCacheEntry entry) {
        result.set(entry);
      }

      @Override
      public void onImageLoadComplete(String callId, ContactCacheEntry entry) {}
    };
  }
}

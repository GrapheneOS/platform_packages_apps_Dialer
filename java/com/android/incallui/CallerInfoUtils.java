/*
 * Copyright (C) 2016 The Android Open Source Project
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

package com.android.incallui;

import android.content.Context;
import android.content.Loader;
import android.content.Loader.OnLoadCompleteListener;
import android.net.Uri;
import android.telecom.TelecomManager;
import android.text.TextUtils;
import com.android.contacts.common.model.Contact;
import com.android.contacts.common.model.ContactLoader;
import com.android.dialer.phonenumbercache.CachedNumberLookupService;
import com.android.dialer.phonenumbercache.CachedNumberLookupService.CachedContactInfo;
import com.android.dialer.phonenumbercache.ContactInfo;
import com.android.dialer.phonenumberutil.PhoneNumberHelper;
import com.android.incallui.call.DialerCall;
import java.util.Arrays;

/** Utility methods for contact and caller info related functionality */
public class CallerInfoUtils {

  public CallerInfoUtils() {}

  static CallerInfo buildCallerInfo(Context context, DialerCall call) {
    CallerInfo info = new CallerInfo();

    info.namePresentation = call.getCnapNamePresentation();
    info.callSubject = call.getCallSubject();
    info.contactExists = false;
    info.countryIso = PhoneNumberHelper.getCurrentCountryIso(context, call.getAccountHandle());

    String number = call.getNumber();
    int forwardingSeparator = getForwardingSeparator(number);
    if (forwardingSeparator >= 0) {
      String[] numbers = number.split("&", -1);
      if (!TextUtils.isEmpty(numbers[1])) {
        info.forwardingNumber = numbers[1];
      }
      number = numbers[0];
    }
    info.numberPresentation =
        getEffectiveNumberPresentation(context, call.getNumberPresentation(), number);
    info.cnapName = getCnapNameForDisplay(call, info.numberPresentation);
    if (info.numberPresentation == TelecomManager.PRESENTATION_ALLOWED) {
      info.phoneNumber = number;

      // A "voicemail:" URI without a number is still a voicemail call.
      if (call.isVoiceMailNumber()) {
        info.markAsVoiceMail(context);
      }
    }

    ContactInfoCache.getInstance(context).maybeInsertCnapInformationIntoCache(context, call, info);

    return info;
  }

  static String getCnapNameForDisplay(DialerCall call, int numberPresentation) {
    String cnapName = call.getCnapName();
    return numberPresentation == TelecomManager.PRESENTATION_ALLOWED
            && call.getCnapNamePresentation() == TelecomManager.PRESENTATION_ALLOWED
            && !TextUtils.isEmpty(cnapName)
        ? cnapName
        : null;
  }

  /**
   * Creates a new {@link CachedContactInfo} from a {@link CallerInfo}
   *
   * @param lookupService the {@link CachedNumberLookupService} used to build a new {@link
   *     CachedContactInfo}
   * @param {@link CallerInfo} object
   * @return a CachedContactInfo object created from this CallerInfo
   * @throws NullPointerException if lookupService or ci are null
   */
  public static CachedContactInfo buildCachedContactInfo(
      CachedNumberLookupService lookupService, CallerInfo ci) {
    ContactInfo info = new ContactInfo();
    info.name = ci.name;
    info.type = ci.numberType;
    info.label = ci.phoneLabel;
    info.number = ci.phoneNumber;
    info.normalizedNumber = ci.normalizedNumber;
    info.photoUri = ci.contactDisplayPhotoUri;
    info.userType = ci.userType;

    CachedContactInfo cacheInfo = lookupService.buildCachedContactInfo(info);
    cacheInfo.setLookupKey(ci.lookupKeyOrNull);
    return cacheInfo;
  }

  static int getEffectiveNumberPresentation(Context context, DialerCall call) {
    String number = call.getNumber();
    int forwardingSeparator = getForwardingSeparator(number);
    if (forwardingSeparator >= 0) {
      number = number.substring(0, forwardingSeparator);
    }
    return getEffectiveNumberPresentation(context, call.getNumberPresentation(), number);
  }

  private static int getForwardingSeparator(String number) {
    return TextUtils.isEmpty(number) || PhoneNumberHelper.isUriNumber(number)
        ? -1
        : number.indexOf('&');
  }

  /** Some networks encode a hidden caller's presentation in the number itself. */
  private static int getEffectiveNumberPresentation(
      Context context, int presentation, String number) {
    if (presentation != TelecomManager.PRESENTATION_ALLOWED || TextUtils.isEmpty(number)) {
      return presentation;
    }
    if (Arrays.asList(context.getResources().getStringArray(R.array.absent_num)).contains(number)
        || isCnapSpecialCaseUnknown(number)) {
      return TelecomManager.PRESENTATION_UNKNOWN;
    }
    if (isCnapSpecialCaseRestricted(number)) {
      return TelecomManager.PRESENTATION_RESTRICTED;
    }
    return presentation;
  }

  private static boolean isCnapSpecialCaseRestricted(String n) {
    return n.equals("PRIVATE") || n.equals("P") || n.equals("RES") || n.equals("PRIVATENUMBER");
  }

  private static boolean isCnapSpecialCaseUnknown(String n) {
    return n.equals("UNAVAILABLE") || n.equals("UNKNOWN") || n.equals("UNA") || n.equals("U");
  }

  /**
   * Send a notification using a {@link ContactLoader} to inform the sync adapter that we are
   * viewing a particular contact, so that it can download the high-res photo.
   */
  public static void sendViewNotification(Context context, Uri contactUri) {
    final ContactLoader loader =
        new ContactLoader(context, contactUri, true /* postViewNotification */);
    loader.registerListener(
        0,
        new OnLoadCompleteListener<Contact>() {
          @Override
          public void onLoadComplete(Loader<Contact> loader, Contact contact) {
            try {
              loader.reset();
            } catch (RuntimeException e) {
              LogUtil.e("CallerInfoUtils.onLoadComplete", "Error resetting loader", e);
            }
          }
        });
    loader.startLoading();
  }

  /** @return conference name for conference call. */
  public static String getConferenceString(Context context, boolean isGenericConference) {
    final int resId =
        isGenericConference ? R.string.generic_conference_call_name : R.string.conference_call_name;
    return context.getResources().getString(resId);
  }
}

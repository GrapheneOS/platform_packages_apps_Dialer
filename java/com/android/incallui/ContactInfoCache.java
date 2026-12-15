/*
 * Copyright (C) 2013 The Android Open Source Project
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

package com.android.incallui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Looper;
import android.os.SystemClock;
import android.os.Trace;
import android.provider.ContactsContract.CommonDataKinds.Phone;
import android.provider.ContactsContract.Contacts;
import android.provider.ContactsContract.DisplayNameSources;
import android.support.annotation.MainThread;
import android.support.annotation.NonNull;
import android.support.annotation.Nullable;
import android.support.annotation.VisibleForTesting;
import android.support.annotation.WorkerThread;
import android.support.v4.content.ContextCompat;
import android.support.v4.os.UserManagerCompat;
import android.telecom.TelecomManager;
import android.telephony.PhoneNumberUtils;
import android.text.TextUtils;
import android.util.ArrayMap;
import android.util.ArraySet;
import com.android.contacts.common.ContactsUtils;
import com.android.dialer.phonenumberutil.PhoneNumberCanonicalizer;
import com.android.dialer.common.Assert;
import com.android.dialer.common.concurrent.DialerExecutor;
import com.android.dialer.common.concurrent.DialerExecutor.Worker;
import com.android.dialer.common.concurrent.DialerExecutorComponent;
import com.android.dialer.common.concurrent.ThreadUtil;
import com.android.dialer.logging.ContactLookupResult;
import com.android.dialer.logging.ContactSource;
import com.android.dialer.oem.CequintCallerIdManager;
import com.android.dialer.oem.CequintCallerIdManager.CequintCallerIdContact;
import com.android.dialer.phonenumbercache.CachedNumberLookupService;
import com.android.dialer.phonenumbercache.CachedNumberLookupService.CachedContactInfo;
import com.android.dialer.phonenumbercache.ContactInfo;
import com.android.dialer.phonenumbercache.PhoneNumberCache;
import com.android.dialer.phonenumberutil.PhoneNumberHelper;
import com.android.dialer.util.MoreStrings;
import com.android.dialer.util.PermissionsUtil;
import com.android.incallui.CallerInfoAsyncQuery.OnQueryCompleteListener;
import com.android.incallui.ContactsAsyncHelper.OnImageLoadCompleteListener;
import com.android.incallui.bindings.PhoneNumberService;
import com.android.incallui.call.DialerCall;
import com.android.incallui.incall.protocol.ContactPhotoType;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Class responsible for querying Contact Information for DialerCall objects. Can perform
 * asynchronous requests to the Contact Provider for information as well as respond synchronously
 * for any data that it currently has cached from previous queries.
 */
public class ContactInfoCache implements OnImageLoadCompleteListener {

  private static final String TAG = ContactInfoCache.class.getSimpleName();
  private static final int CONTACT_QUERY_TOKEN = -1;
  private static final int TOKEN_UPDATE_PHOTO_FOR_CALL_STATE = 0;
  private static ContactInfoCache cache = null;
  private final Context context;
  private final PhoneNumberService phoneNumberService;
  // Synchronize on infoMap when changing the current query or publishing its results.
  private final ConcurrentHashMap<String, ContactCacheEntry> infoMap = new ConcurrentHashMap<>();
  private final Map<String, Set<ContactInfoCacheCallback>> callBacks = new ArrayMap<>();
  private final DialerExecutor<CnapInformationWrapper> cachedNumberLookupExecutor;

  private static class CachedNumberLookupWorker implements Worker<CnapInformationWrapper, Void> {
    @Nullable
    @Override
    public Void doInBackground(@Nullable CnapInformationWrapper input) {
      if (input == null) {
        return null;
      }
      ContactInfo contactInfo = new ContactInfo();
      CachedContactInfo cacheInfo = input.service.buildCachedContactInfo(contactInfo);
      cacheInfo.setSource(ContactSource.Type.SOURCE_TYPE_CNAP, "CNAP", 0);
      contactInfo.name = input.cnapName;
      contactInfo.number = input.number;
      try {
        final JSONObject contactRows =
            new JSONObject()
                .put(
                    Phone.CONTENT_ITEM_TYPE,
                    new JSONObject().put(Phone.NUMBER, contactInfo.number));
        final String jsonString =
            new JSONObject()
                .put(Contacts.DISPLAY_NAME, contactInfo.name)
                .put(Contacts.DISPLAY_NAME_SOURCE, DisplayNameSources.STRUCTURED_NAME)
                .put(Contacts.CONTENT_ITEM_TYPE, contactRows)
                .toString();
        cacheInfo.setLookupKey(jsonString);
      } catch (JSONException e) {
        Log.w(TAG, "Creation of lookup key failed when caching CNAP information");
      }
      input.service.addContact(input.context.getApplicationContext(), cacheInfo);
      return null;
    }
  }

  private ContactInfoCache(Context context) {
    Trace.beginSection("ContactInfoCache constructor");
    this.context = context;
    phoneNumberService = Bindings.get(context).newPhoneNumberService(context);
    cachedNumberLookupExecutor =
        DialerExecutorComponent.get(this.context)
            .dialerExecutorFactory()
            .createNonUiTaskBuilder(new CachedNumberLookupWorker())
            .build();
    Trace.endSection();
  }

  public static synchronized ContactInfoCache getInstance(Context mContext) {
    if (cache == null) {
      cache = new ContactInfoCache(mContext.getApplicationContext());
    }
    return cache;
  }

  static ContactCacheEntry buildCacheEntryFromCall(Context context, DialerCall call) {
    final ContactCacheEntry entry = new ContactCacheEntry();

    // TODO: get rid of caller info.
    final CallerInfo info = CallerInfoUtils.buildCallerInfo(context, call);
    populateCacheEntry(context, info, entry, info.numberPresentation);
    entry.updateCnapName(call, info.numberPresentation);
    return entry;
  }

  /** Populate a cache entry from a call (which got converted into a caller info). */
  private static void populateCacheEntry(
      @NonNull Context context,
      @NonNull CallerInfo info,
      @NonNull ContactCacheEntry cce,
      int presentation) {
    Objects.requireNonNull(info);
    String displayName = null;
    String displayNumber = null;
    String label = null;
    boolean isSipCall = false;

    // It appears that there is a small change in behaviour with the
    // PhoneUtils' startGetCallerInfo whereby if we query with an
    // empty number, we will get a valid CallerInfo object, but with
    // fields that are all null, and the isTemporary boolean input
    // parameter as true.

    // In the past, we would see a NULL callerinfo object, but this
    // ends up causing null pointer exceptions elsewhere down the
    // line in other cases, so we need to make this fix instead. It
    // appears that this was the ONLY call to PhoneUtils
    // .getCallerInfo() that relied on a NULL CallerInfo to indicate
    // an unknown contact.

    // Currently, info.phoneNumber may actually be a SIP address, and
    // if so, it might sometimes include the "sip:" prefix. That
    // prefix isn't really useful to the user, though, so strip it off
    // if present. (For any other URI scheme, though, leave the
    // prefix alone.)
    // TODO: It would be cleaner for CallerInfo to explicitly support
    // SIP addresses instead of overloading the "phoneNumber" field.
    // Then we could remove this hack, and instead ask the CallerInfo
    // for a "user visible" form of the SIP address.
    String number = info.phoneNumber;

    if (!TextUtils.isEmpty(number)) {
      isSipCall = PhoneNumberHelper.isUriNumber(number);
      if (number.startsWith("sip:")) {
        number = number.substring(4);
      }
    }

    if (TextUtils.isEmpty(info.name)) {
      // No valid "name" in the CallerInfo, so fall back to
      // something else.
      // (Typically, we promote the phone number up to the "name" slot
      // onscreen, and possibly display a descriptive string in the
      // "number" slot.)
      if (TextUtils.isEmpty(number)) {
        // No name *or* number! Display a generic "unknown" string
        // (or potentially some other default based on the presentation.)
        displayName = getPresentationString(context, presentation, info.callSubject);
        Log.d(TAG, "  ==> no name *or* number! displayName = " + displayName);
      } else if (presentation != TelecomManager.PRESENTATION_ALLOWED) {
        // This case should never happen since the network should never send a phone #
        // AND a restricted presentation. However we leave it here in case of weird
        // network behavior
        displayName = getPresentationString(context, presentation, info.callSubject);
        Log.d(TAG, "  ==> presentation not allowed! displayName = " + displayName);
      } else {
        // No name; all we have is a number. This is the typical
        // case when an incoming call doesn't match any contact,
        // or if you manually dial an outgoing number using the
        // dialpad.
        displayNumber = PhoneNumberHelper.formatNumber(context, number, info.countryIso);

        Log.d(
            TAG,
            "  ==>  no name; falling back to number:"
                + " displayNumber '"
                + Log.pii(displayNumber)
                + "'");
      }
    } else {
      // We do have a valid "name" in the CallerInfo. Display that
      // in the "name" slot, and the phone number in the "number" slot.
      if (presentation != TelecomManager.PRESENTATION_ALLOWED) {
        // This case should never happen since the network should never send a name
        // AND a restricted presentation. However we leave it here in case of weird
        // network behavior
        displayName = getPresentationString(context, presentation, info.callSubject);
        Log.d(
            TAG,
            "  ==> valid name, but presentation not allowed!" + " displayName = " + displayName);
      } else {
        // Causes cce.namePrimary to be set as info.name below. CallCardPresenter will
        // later determine whether to use the name or nameAlternative when presenting
        displayName = info.name;
        cce.nameAlternative = info.nameAlternative;
        displayNumber = PhoneNumberHelper.formatNumber(context, number, info.countryIso);
        label = info.phoneLabel;
        Log.d(
            TAG,
            "  ==>  name is present in CallerInfo: displayName '"
                + displayName
                + "', displayNumber '"
                + displayNumber
                + "'");
      }
    }

    cce.namePrimary = displayName;
    cce.nameWithoutCnap = displayName;
    cce.canUseCnapName =
        presentation == TelecomManager.PRESENTATION_ALLOWED
            && !info.isEmergencyNumber()
            && !info.isVoiceMailNumber()
            && TextUtils.isEmpty(info.name);
    cce.number = displayNumber;
    cce.location = info.geoDescription;
    cce.label = label;
    cce.isSipCall = isSipCall;
    cce.userType = info.userType;
    cce.normalizedNumber = info.normalizedNumber;
    cce.shouldShowLocation = info.shouldShowGeoDescription;
    cce.isEmergencyNumber = info.isEmergencyNumber();
    cce.isVoicemailNumber = info.isVoiceMailNumber();

    if (info.contactExists) {
      cce.contactLookupResult = info.contactLookupResultType;
    }
  }

  /** Gets name strings based on some special presentation modes and the associated custom label. */
  private static String getPresentationString(
      Context context, int presentation, String customLabel) {
    String name = context.getString(R.string.unknown);
    if (!TextUtils.isEmpty(customLabel)
        && ((presentation == TelecomManager.PRESENTATION_UNKNOWN)
            || (presentation == TelecomManager.PRESENTATION_RESTRICTED))) {
      name = customLabel;
      return name;
    } else {
      if (presentation == TelecomManager.PRESENTATION_RESTRICTED) {
        name = PhoneNumberHelper.getDisplayNameForRestrictedNumber(context);
      } else if (presentation == TelecomManager.PRESENTATION_PAYPHONE) {
        name = context.getString(R.string.payphone);
      }
    }
    return name;
  }

  @MainThread
  ContactCacheEntry getInfo(DialerCall call) {
    ContactCacheEntry entry = infoMap.get(call.getId());
    int presentation = CallerInfoUtils.getEffectiveNumberPresentation(context, call);
    if (entry == null || entry.queryToken.presentation != presentation) {
      return null;
    }
    entry.updateCnapName(call, presentation);
    return entry;
  }

  private static final class CnapInformationWrapper {
    final String number;
    final String cnapName;
    final Context context;
    final CachedNumberLookupService service;

    CnapInformationWrapper(
        String number, String cnapName, Context context, CachedNumberLookupService service) {
      this.number = number;
      this.cnapName = cnapName;
      this.context = context;
      this.service = service;
    }
  }

  void maybeInsertCnapInformationIntoCache(
      Context context, final DialerCall call, final CallerInfo info) {
    final CachedNumberLookupService cachedNumberLookupService =
        PhoneNumberCache.get(context).getCachedNumberLookupService();
    if (!UserManagerCompat.isUserUnlocked(context)) {
      Log.i(TAG, "User locked, not inserting cnap info into cache");
      return;
    }
    if (cachedNumberLookupService == null
        || TextUtils.isEmpty(info.cnapName)
        || infoMap.get(call.getId()) != null) {
      return;
    }
    Log.i(TAG, "Found contact with CNAP name - inserting into cache");

    cachedNumberLookupExecutor.executeParallel(
        new CnapInformationWrapper(
            call.getNumber(), info.cnapName, context, cachedNumberLookupService));
  }

  /**
   * Requests contact data for the DialerCall object passed in. Returns the data through callback.
   */
  @MainThread
  public void findInfo(
      @NonNull final DialerCall call,
      final boolean isIncoming,
      @NonNull ContactInfoCacheCallback callback) {
    Trace.beginSection("ContactInfoCache.findInfo");
    Assert.isMainThread();
    Objects.requireNonNull(callback);

    final String callId = call.getId();
    final int presentation = CallerInfoUtils.getEffectiveNumberPresentation(context, call);
    final CallerInfoQueryToken queryToken = new CallerInfoQueryToken(call, presentation);
    try {
      ContactCacheEntry cachedEntry = infoMap.get(callId);
      if (cachedEntry != null
          && cachedEntry.queryToken.presentation == presentation
          && (call.isConferenceCall()
              || TextUtils.equals(cachedEntry.queryToken.number, queryToken.number))) {
        Set<ContactInfoCacheCallback> callbacks = callBacks.get(callId);
        if (callbacks != null) {
          callbacks.add(callback);
        }
        cachedEntry.updateCnapName(call, presentation);
        callback.onContactInfoComplete(callId, cachedEntry);
        return;
      }

      callBacks.computeIfAbsent(callId, id -> new ArraySet<>()).add(callback);
      CallerInfo callerInfo = CallerInfoUtils.buildCallerInfo(context, call);
      boolean willQuery =
          presentation == TelecomManager.PRESENTATION_ALLOWED
              && PermissionsUtil.hasContactsReadPermissions(context);
      ContactCacheEntry initialEntry = buildEntry(context, callerInfo, presentation);
      initialEntry.hasPendingContactLookup = willQuery;
      initialEntry.updateCnapName(call, presentation);
      synchronized (infoMap) {
        cachedEntry = infoMap.get(callId);
        // Keep the existing display during a number-only requery to avoid flicker. A change in
        // presentation must discard all previous identity data before notifying any listener.
        if (willQuery
            && cachedEntry != null
            && cachedEntry.queryToken.presentation == presentation) {
          cachedEntry.queryToken = queryToken;
          cachedEntry.hasPendingContactLookup = true;
          initialEntry = null;
        } else {
          initialEntry.queryToken = queryToken;
          infoMap.put(callId, initialEntry);
        }
      }
      if (initialEntry != null) {
        sendInfoNotifications(callId, initialEntry, !willQuery);
      }
      if (willQuery && getEntryForQuery(queryToken) != null) {
        // noinspection MissingPermission
        CallerInfoAsyncQuery.startQuery(
            CONTACT_QUERY_TOKEN,
            context,
            callerInfo,
            new FindInfoCallback(isIncoming, queryToken, callerInfo.cnapName),
            null);
      }
    } finally {
      Trace.endSection();
    }
  }

  @WorkerThread
  private void storeContactResult(CallerInfo callerInfo, CallerInfoQueryToken queryToken) {
    ContactCacheEntry existingCacheEntry = getEntryForQuery(queryToken);
    if (existingCacheEntry == null) {
      return;
    }

    // Mark it as emergency/voicemail if the cache exists and was emergency/voicemail before the
    // number changed.
    if (existingCacheEntry.isEmergencyNumber) {
      callerInfo.markAsEmergency(context);
    } else if (existingCacheEntry.isVoicemailNumber) {
      callerInfo.markAsVoiceMail(context);
    }

    ContactCacheEntry cacheEntry = buildEntry(context, callerInfo, queryToken.presentation);
    cacheEntry.queryToken = queryToken;
    cacheEntry.hasPendingContactLookup = true;
    populateNormalizedNumber(context, callerInfo, cacheEntry);
    synchronized (infoMap) {
      existingCacheEntry = getEntryForQuery(queryToken);
      if (existingCacheEntry == null) {
        return;
      }
      // A change in number formatting can resolve to the same contact photo.
      if (cacheEntry.displayPhotoUri != null
          && cacheEntry.displayPhotoUri.equals(existingCacheEntry.displayPhotoUri)
          && existingCacheEntry.photo != null) {
        cacheEntry.photo = existingCacheEntry.photo;
        cacheEntry.photoType = existingCacheEntry.photoType;
      }
      infoMap.put(queryToken.callId, cacheEntry);
    }
  }

  @WorkerThread
  @VisibleForTesting
  static void populateNormalizedNumber(
      Context context, CallerInfo callerInfo, ContactCacheEntry cacheEntry) {
    if (!cacheEntry.isLocalContact() || !TextUtils.isEmpty(cacheEntry.normalizedNumber)) {
      return;
    }
    // Pre-answer UI decisions use this cache entry; normalize on the worker path so they match
    // automatic recording start decisions without doing number parsing on the main thread.
    cacheEntry.normalizedNumber = canonicalizeRawNumber(context, callerInfo.phoneNumber);
    Log.i(
        TAG,
        "Populated local contact normalized number: "
            + !TextUtils.isEmpty(cacheEntry.normalizedNumber));
  }

  @WorkerThread
  @Nullable
  private static String canonicalizeRawNumber(Context context, @Nullable String rawNumber) {
    if (TextUtils.isEmpty(rawNumber)) {
      return null;
    }
    try {
      return PhoneNumberCanonicalizer.canonicalize(context, rawNumber);
    } catch (RuntimeException e) {
      return null;
    }
  }

  private void maybeUpdateFromCequintCallerId(
      CallerInfo callerInfo, String cnapName, boolean isIncoming) {
    if (!CequintCallerIdManager.isCequintCallerIdEnabled(context)) {
      return;
    }
    if (callerInfo.phoneNumber == null) {
      return;
    }
    CequintCallerIdContact cequintCallerIdContact =
        CequintCallerIdManager.getCequintCallerIdContactForCall(
            context, callerInfo.phoneNumber, cnapName, isIncoming);

    if (cequintCallerIdContact == null) {
      return;
    }
    boolean hasUpdate = false;

    if (TextUtils.isEmpty(callerInfo.name) && !TextUtils.isEmpty(cequintCallerIdContact.name())) {
      callerInfo.name = cequintCallerIdContact.name();
      hasUpdate = true;
    }
    if (!TextUtils.isEmpty(cequintCallerIdContact.geolocation())) {
      callerInfo.geoDescription = cequintCallerIdContact.geolocation();
      callerInfo.shouldShowGeoDescription = true;
      hasUpdate = true;
    }
    // Don't overwrite photo in local contacts.
    if (!callerInfo.contactExists
        && callerInfo.contactDisplayPhotoUri == null
        && cequintCallerIdContact.photoUri() != null) {
      callerInfo.contactDisplayPhotoUri = Uri.parse(cequintCallerIdContact.photoUri());
      hasUpdate = true;
    }
    // Set contact to exist to avoid phone number service lookup.
    if (hasUpdate) {
      callerInfo.contactExists = true;
      callerInfo.contactLookupResultType = ContactLookupResult.Type.CEQUINT;
    }
  }

  /**
   * Implemented for ContactsAsyncHelper.OnImageLoadCompleteListener interface. Update contact photo
   * when image is loaded in worker thread.
   */
  @WorkerThread
  @Override
  public void onImageLoaded(int token, Drawable photo, Bitmap photoIcon, Object cookie) {
    Assert.isWorkerThread();
    CallerInfoQueryToken queryToken = (CallerInfoQueryToken) cookie;
    synchronized (infoMap) {
      ContactCacheEntry entry = getEntryForQuery(queryToken);
      if (entry == null) {
        return;
      }

      if (photo != null) {
        entry.photo = photo;
        entry.photoType = ContactPhotoType.CONTACT;
      } else if (photoIcon != null) {
        entry.photo = new BitmapDrawable(context.getResources(), photoIcon);
        entry.photoType = ContactPhotoType.CONTACT;
      } else {
        entry.photo = null;
        entry.photoType = ContactPhotoType.DEFAULT_PLACEHOLDER;
      }
    }
  }

  /**
   * Implemented for ContactsAsyncHelper.OnImageLoadCompleteListener interface. make sure that the
   * call state is reflected after the image is loaded.
   */
  @MainThread
  @Override
  public void onImageLoadComplete(int token, Drawable photo, Bitmap photoIcon, Object cookie) {
    Assert.isMainThread();
    CallerInfoQueryToken queryToken = (CallerInfoQueryToken) cookie;
    ContactCacheEntry entry = getCurrentEntryForQuery(queryToken);
    if (entry == null) {
      return;
    }
    final Set<ContactInfoCacheCallback> callbacks = callBacks.remove(queryToken.callId);
    if (callbacks != null && entry.photo != null) {
      for (ContactInfoCacheCallback callback : callbacks) {
        if (getEntryForQuery(queryToken) != entry) {
          return;
        }
        callback.onImageLoadComplete(queryToken.callId, entry);
      }
    }
  }

  /** Blows away the stored cache values. */
  @MainThread
  public void clearCache() {
    Assert.isMainThread();
    synchronized (infoMap) {
      infoMap.clear();
    }
    callBacks.clear();
  }

  private ContactCacheEntry buildEntry(Context context, CallerInfo info, int presentation) {
    final ContactCacheEntry cce = new ContactCacheEntry();
    populateCacheEntry(context, info, cce, presentation);

    // This will only be true for emergency numbers
    if (info.photoResource != 0) {
      cce.photo = ContextCompat.getDrawable(context, info.photoResource);
    } else if (info.isCachedPhotoCurrent) {
      if (info.cachedPhoto != null) {
        cce.photo = info.cachedPhoto;
        cce.photoType = ContactPhotoType.CONTACT;
      } else {
        cce.photoType = ContactPhotoType.DEFAULT_PLACEHOLDER;
      }
    } else {
      cce.displayPhotoUri = info.contactDisplayPhotoUri;
      cce.photo = null;
    }

    if (info.lookupKeyOrNull != null && info.contactIdOrZero != 0) {
      cce.lookupUri = Contacts.getLookupUri(info.contactIdOrZero, info.lookupKeyOrNull);
    } else {
      Log.v(TAG, "lookup key is null or contact ID is 0 on M. Don't create a lookup uri.");
      cce.lookupUri = null;
    }

    cce.lookupKey = info.lookupKeyOrNull;
    cce.contactRingtoneUri = info.contactRingtoneUri;
    if (cce.contactRingtoneUri == null || Uri.EMPTY.equals(cce.contactRingtoneUri)) {
      cce.contactRingtoneUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE);
    }

    return cce;
  }

  /** Sends the updated information to call the callbacks for the entry. */
  @MainThread
  private void sendInfoNotifications(String callId, ContactCacheEntry entry, boolean complete) {
    Trace.beginSection("ContactInfoCache.sendInfoNotifications");
    Assert.isMainThread();
    final Set<ContactInfoCacheCallback> callbacks =
        complete ? callBacks.remove(callId) : callBacks.get(callId);
    CallerInfoQueryToken queryToken = entry.queryToken;
    try {
      if (callbacks != null) {
        for (ContactInfoCacheCallback callback : new ArraySet<>(callbacks)) {
          if (getEntryForQuery(queryToken) != entry) {
            return;
          }
          callback.onContactInfoComplete(callId, entry);
        }
      }
    } finally {
      Trace.endSection();
    }
  }

  /** Callback interface for the contact query. */
  public interface ContactInfoCacheCallback {

    void onContactInfoComplete(String callId, ContactCacheEntry entry);

    void onImageLoadComplete(String callId, ContactCacheEntry entry);
  }

  /** This is cached contact info, which should be the ONLY info used by UI. */
  public static class ContactCacheEntry {

    public String namePrimary;
    public String nameAlternative;
    private String nameWithoutCnap;
    private boolean canUseCnapName;
    public String number;
    public String location;
    public String label;
    public Drawable photo;
    @ContactPhotoType int photoType;
    boolean isSipCall;
    boolean hasPendingContactLookup;
    /** Either a display photo or a thumbnail URI. */
    Uri displayPhotoUri;

    public Uri lookupUri; // Sent to NotificationMananger
    public String lookupKey;
    public ContactLookupResult.Type contactLookupResult = ContactLookupResult.Type.NOT_FOUND;
    public long userType = ContactsUtils.USER_TYPE_CURRENT;
    Uri contactRingtoneUri;
    private volatile CallerInfoQueryToken queryToken;
    String normalizedNumber;

    boolean shouldShowLocation;

    boolean isBusiness;
    boolean isEmergencyNumber;
    boolean isVoicemailNumber;

    /** Resolves the carrier fallback on the main thread using the current Telecom details. */
    private void updateCnapName(DialerCall call, int presentation) {
      if (canUseCnapName) {
        String cnapName = CallerInfoUtils.getCnapNameForDisplay(call, presentation);
        namePrimary = cnapName == null ? nameWithoutCnap : cnapName;
      }
    }

    public boolean isLocalContact() {
      return contactLookupResult == ContactLookupResult.Type.LOCAL_CONTACT;
    }

    public boolean hasPendingContactLookup() {
      return hasPendingContactLookup;
    }

    @Nullable
    public String getNormalizedNumber() {
      return normalizedNumber;
    }

    @Override
    public String toString() {
      return "ContactCacheEntry{"
          + "name='"
          + MoreStrings.toSafeString(namePrimary)
          + '\''
          + ", nameAlternative='"
          + MoreStrings.toSafeString(nameAlternative)
          + '\''
          + ", number='"
          + MoreStrings.toSafeString(number)
          + '\''
          + ", location='"
          + MoreStrings.toSafeString(location)
          + '\''
          + ", label='"
          + label
          + '\''
          + ", photo="
          + photo
          + ", isSipCall="
          + isSipCall
          + ", displayPhotoUri="
          + displayPhotoUri
          + ", contactLookupResult="
          + contactLookupResult
          + ", userType="
          + userType
          + ", contactRingtoneUri="
          + contactRingtoneUri
          + ", normalizedNumber="
          + MoreStrings.toSafeString(normalizedNumber)
          + ", shouldShowLocation="
          + shouldShowLocation
          + ", isEmergencyNumber="
          + isEmergencyNumber
          + ", isVoicemailNumber="
          + isVoicemailNumber
          + '}';
    }
  }

  private class FindInfoCallback implements OnQueryCompleteListener {

    private final boolean isIncoming;
    private final CallerInfoQueryToken queryToken;
    private final String cnapName;

    FindInfoCallback(boolean isIncoming, CallerInfoQueryToken queryToken, String cnapName) {
      this.isIncoming = isIncoming;
      this.queryToken = queryToken;
      this.cnapName = cnapName;
    }

    @Override
    public void onDataLoaded(int token, Object cookie, CallerInfo ci) {
      Assert.isWorkerThread();
      if (getEntryForQuery(queryToken) == null) {
        return;
      }
      long start = SystemClock.uptimeMillis();
      maybeUpdateFromCequintCallerId(ci, cnapName, isIncoming);
      long time = SystemClock.uptimeMillis() - start;
      Log.d(TAG, "Cequint Caller Id look up takes " + time + " ms.");
      storeContactResult(ci, queryToken);
    }

    @Override
    public void onQueryComplete(int token, Object cookie, CallerInfo callerInfo) {
      Trace.beginSection("ContactInfoCache.FindInfoCallback.onQueryComplete");
      Assert.isMainThread();
      String callId = queryToken.callId;
      ContactCacheEntry cacheEntry = getCurrentEntryForQuery(queryToken);
      if (cacheEntry == null) {
        Trace.endSection();
        return;
      }
      cacheEntry.hasPendingContactLookup = false;
      // Before issuing a request for more data from other services, we only check that the
      // contact wasn't found in the local DB.  We don't check the if the cache entry already
      // has a name because we allow overriding cnap data with data from other services.
      if (!callerInfo.contactExists && phoneNumberService != null) {
        sendInfoNotifications(callId, cacheEntry, false);
        if (getEntryForQuery(queryToken) == cacheEntry) {
          phoneNumberService.getPhoneNumberInfo(
              cacheEntry.number, new PhoneNumberServiceListener(queryToken));
        }
      } else {
        boolean loadPhoto = cacheEntry.displayPhotoUri != null && cacheEntry.photo == null;
        if (loadPhoto) {
          ContactsAsyncHelper.startObtainPhotoAsync(
              TOKEN_UPDATE_PHOTO_FOR_CALL_STATE,
              context,
              cacheEntry.displayPhotoUri,
              ContactInfoCache.this,
              queryToken);
        }
        sendInfoNotifications(callId, cacheEntry, !loadPhoto);
      }
      Trace.endSection();
    }
  }

  private class PhoneNumberServiceListener implements PhoneNumberService.NumberLookupListener {

    private final CallerInfoQueryToken queryToken;

    PhoneNumberServiceListener(CallerInfoQueryToken queryToken) {
      this.queryToken = queryToken;
    }

    @Override
    public void onPhoneNumberInfoComplete(final PhoneNumberService.PhoneNumberInfo info) {
      if (Looper.myLooper() == Looper.getMainLooper()) {
        storeRemoteResult(info);
      } else {
        ThreadUtil.postOnUiThread(() -> storeRemoteResult(info));
      }
    }

    private void storeRemoteResult(PhoneNumberService.PhoneNumberInfo info) {
      String callId = queryToken.callId;
      ContactCacheEntry oldEntry = getCurrentEntryForQuery(queryToken);
      if (oldEntry == null) {
        return;
      }

      // If we got a miss, this is the end of the lookup pipeline,
      // so clear the callbacks and return.
      if (info == null) {
        Log.d(TAG, "Contact lookup done. Remote contact not found.");
        callBacks.remove(callId);
        return;
      }
      ContactCacheEntry entry = new ContactCacheEntry();
      entry.queryToken = queryToken;
      entry.namePrimary = info.getDisplayName();
      entry.number = info.getNumber();
      entry.contactLookupResult = info.getLookupSource();
      entry.isBusiness = info.isBusiness();
      final int type = info.getPhoneType();
      final String label = info.getPhoneLabel();
      if (type == Phone.TYPE_CUSTOM) {
        entry.label = label;
      } else {
        final CharSequence typeStr = Phone.getTypeLabel(context.getResources(), type, label);
        entry.label = typeStr == null ? null : typeStr.toString();
      }
      // Location and contact-specific ringtone are obtained from local lookup.
      entry.location = oldEntry.location;
      entry.shouldShowLocation = oldEntry.shouldShowLocation;
      entry.contactRingtoneUri = oldEntry.contactRingtoneUri;

      // If no image and it's a business, switch to using the default business avatar.
      if (info.getImageUrl() == null && info.isBusiness()) {
        Log.d(TAG, "Business has no image. Using default.");
        entry.photoType = ContactPhotoType.BUSINESS;
      }

      Log.d(TAG, "put entry into map: " + entry);
      synchronized (infoMap) {
        if (getEntryForQuery(queryToken) != oldEntry) {
          return;
        }
        infoMap.put(callId, entry);
      }
      sendInfoNotifications(callId, entry, info.getImageUrl() == null);
    }
  }

  private static final class CallerInfoQueryToken {
    final String callId;
    final DialerCall call;
    final String number;
    final int presentation;

    CallerInfoQueryToken(DialerCall call, int presentation) {
      this.callId = call.getId();
      this.call = call;
      this.number = PhoneNumberUtils.stripSeparators(call.getNumber());
      this.presentation = presentation;
    }
  }

  private ContactCacheEntry getEntryForQuery(CallerInfoQueryToken queryToken) {
    ContactCacheEntry entry = infoMap.get(queryToken.callId);
    return entry != null && entry.queryToken == queryToken ? entry : null;
  }

  @MainThread
  private ContactCacheEntry getCurrentEntryForQuery(CallerInfoQueryToken queryToken) {
    ContactCacheEntry entry = getEntryForQuery(queryToken);
    if (entry == null
        || CallerInfoUtils.getEffectiveNumberPresentation(context, queryToken.call)
            != queryToken.presentation
        || !TextUtils.equals(
            PhoneNumberUtils.stripSeparators(queryToken.call.getNumber()), queryToken.number)) {
      return null;
    }
    entry.updateCnapName(queryToken.call, queryToken.presentation);
    return entry;
  }
}

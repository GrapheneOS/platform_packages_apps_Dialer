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

import android.support.annotation.Nullable;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * Decodes the IMAP password AT&T sends in the {@code p=} field of its visual voicemail
 * provisioning message.
 *
 * <p>The field is base64. Under it are up to ten characters in the range 0x50 to 0x5F followed by
 * plain decimal digits. Each of the first ten characters hides one decimal digit:
 *
 * <pre>{@code digit = (character & 0x0F) ^ SECRET[i] ^ (i-th digit of the line's number)}</pre>
 *
 * <p>The scheme under the base64 layer is the one published by Chris Beckmeyer in 2024 for the
 * voicemail PIN. The base64 layer and its use for a server-issued password were observed on a live
 * line in 2026. This class has no Android dependencies so that it can be tested on a plain JVM.
 */
public final class AdvvmPasswordCipher {

  /** Number of leading characters that are ciphered. The rest are sent as plain digits. */
  private static final int CIPHERED_LENGTH = 10;

  private static final int[] SECRET = {12, 5, 3, 11, 9, 4, 5, 3, 8, 14};

  private AdvvmPasswordCipher() {}

  /**
   * @param encoded the {@code p=} value as received
   * @param phoneNumber the line's number, as sent in the same message's {@code m=} field. A
   *     leading US country code and punctuation are ignored.
   * @return the password, or {@code null} if either argument does not have the expected form.
   *     Nothing is guessed: a value that does not decode to decimal digits is rejected.
   */
  @Nullable
  public static String decode(@Nullable String encoded, @Nullable String phoneNumber) {
    int[] phoneDigits = nationalNumberDigits(phoneNumber);
    if (encoded == null || encoded.isEmpty() || phoneDigits == null) {
      return null;
    }
    String ciphered;
    try {
      ciphered = new String(Base64.getDecoder().decode(encoded), StandardCharsets.ISO_8859_1);
    } catch (IllegalArgumentException e) {
      return null;
    }
    if (ciphered.isEmpty()) {
      return null;
    }
    StringBuilder password = new StringBuilder(ciphered.length());
    for (int i = 0; i < ciphered.length(); i++) {
      char c = ciphered.charAt(i);
      int digit;
      if (i < CIPHERED_LENGTH) {
        if (c < 0x50 || c > 0x5F) {
          return null;
        }
        digit = (c & 0x0F) ^ SECRET[i] ^ phoneDigits[i];
      } else {
        digit = c - '0';
      }
      if (digit < 0 || digit > 9) {
        return null;
      }
      password.append((char) ('0' + digit));
    }
    return password.toString();
  }

  /** Returns the ten digits of a US national number, or {@code null} if there are not ten. */
  @Nullable
  private static int[] nationalNumberDigits(@Nullable String phoneNumber) {
    if (phoneNumber == null) {
      return null;
    }
    StringBuilder digits = new StringBuilder();
    for (int i = 0; i < phoneNumber.length(); i++) {
      char c = phoneNumber.charAt(i);
      if (c >= '0' && c <= '9') {
        digits.append(c);
      }
    }
    if (digits.length() == CIPHERED_LENGTH + 1 && digits.charAt(0) == '1') {
      digits.deleteCharAt(0);
    }
    if (digits.length() != CIPHERED_LENGTH) {
      return null;
    }
    int[] result = new int[CIPHERED_LENGTH];
    for (int i = 0; i < CIPHERED_LENGTH; i++) {
      result[i] = digits.charAt(i) - '0';
    }
    return result;
  }
}

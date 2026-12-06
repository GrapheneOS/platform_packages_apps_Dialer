package com.android.voicemail.impl.sms;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.junit.Test;

/** Runs on a plain JVM as well as on a device: the class under test has no Android dependencies. */
public final class AdvvmPasswordCipherTest {

  // Published by Chris Beckmeyer in 2024 for a throwaway line. Row n is the ciphered form of the
  // ten-digit value made of ten copies of digit n.
  private static final String PUBLISHED_NUMBER = "7345839476";
  private static final String[] PUBLISHED_TABLE = {
    "[VW^QW\\W_X", "ZWV_PV]V^Y", "YTU\\SU^U]Z", "XUT]RT_T\\[", "_RSZUSXS[\\",
    "^SR[TRYRZ]", "]PQXWQZQY^", "\\QPYVP[PX_", "S^_VY_T_WP", "R_^WX^U^VQ",
  };

  // Made up for this test. The number is in the range reserved for fiction.
  private static final String FICTIONAL_NUMBER = "2065550100";
  private static final String FICTIONAL_PASSWORD = "314159265358979";
  private static final String FICTIONAL_ENCODED = "XVRRX1lYV1RdXTU4OTc5";

  private static String base64(String s) {
    return Base64.getEncoder().encodeToString(s.getBytes(StandardCharsets.ISO_8859_1));
  }

  @Test
  public void decode_publishedTable() {
    for (int digit = 0; digit < PUBLISHED_TABLE.length; digit++) {
      StringBuilder expected = new StringBuilder();
      for (int i = 0; i < 10; i++) {
        expected.append(digit);
      }
      assertEquals(
          expected.toString(),
          AdvvmPasswordCipher.decode(base64(PUBLISHED_TABLE[digit]), PUBLISHED_NUMBER));
    }
  }

  @Test
  public void decode_publishedExample() {
    assertEquals(
        "0123456789", AdvvmPasswordCipher.decode(base64("[WU]URZPWQ"), PUBLISHED_NUMBER));
  }

  @Test
  public void decode_fifteenDigitPassword_lastFiveArePlain() {
    assertEquals(
        FICTIONAL_PASSWORD, AdvvmPasswordCipher.decode(FICTIONAL_ENCODED, FICTIONAL_NUMBER));
  }

  @Test
  public void decode_shorterThanTenCharacters() {
    assertEquals("0123", AdvvmPasswordCipher.decode(base64("[WU]"), PUBLISHED_NUMBER));
  }

  @Test
  public void decode_acceptsNumberWithCountryCodeAndPunctuation() {
    assertEquals(
        FICTIONAL_PASSWORD, AdvvmPasswordCipher.decode(FICTIONAL_ENCODED, "+1 (206) 555-0100"));
  }

  @Test
  public void decode_rejectsMalformedInput() {
    assertNull(AdvvmPasswordCipher.decode(null, FICTIONAL_NUMBER));
    assertNull(AdvvmPasswordCipher.decode("", FICTIONAL_NUMBER));
    assertNull(AdvvmPasswordCipher.decode(FICTIONAL_ENCODED, null));
    assertNull(AdvvmPasswordCipher.decode(FICTIONAL_ENCODED, ""));
    assertNull(AdvvmPasswordCipher.decode(FICTIONAL_ENCODED, "5550100"));
    assertNull(AdvvmPasswordCipher.decode("not base64 !!", FICTIONAL_NUMBER));
    // Valid base64, but the first ten characters are outside the cipher's range.
    assertNull(AdvvmPasswordCipher.decode(base64("0123456789"), FICTIONAL_NUMBER));
    // Characters after the tenth must be digits.
    assertNull(AdvvmPasswordCipher.decode(base64("[VW^QW\\W_XA"), PUBLISHED_NUMBER));
    // In range, but decodes to a value above nine for this number.
    assertNull(AdvvmPasswordCipher.decode(base64("PPPPPPPPPP"), "0000000000"));
  }
}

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
import com.android.voicemail.impl.OmtpConstants;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * The message AT&T's visual voicemail service sends as a data SMS on port 5499.
 *
 * <p>One format serves two purposes. As observed in 2026 (the angle brackets are placeholders):
 *
 * <pre>{@code
 * <host>:80?f=0&v=900&m=<number>&p=<password>&P=<password>&S=I&s=443&i=5143/6143&t=<user>
 * <host>:80?f=0&v=900&m=<number>&p=&S=I&s=443&i=5143/6143&t=<user>
 * }</pre>
 *
 * <p>The first is the reply to a provisioning request and carries the IMAP credentials. The second
 * arrives when the mailbox changes and carries no password. The host in the second form is not
 * necessarily the one that accepts the stored credentials, so only the first form is used as a
 * source of connection details.
 *
 * <p>Fields used: {@code m} is the line's number, {@code p} the encoded IMAP password (see {@link
 * AdvvmPasswordCipher}), {@code S} the provisioning state, {@code i} the IMAP ports as {@code
 * <STARTTLS port>/<TLS port>}, and {@code t} the IMAP user name. The meaning of {@code f}, {@code
 * v}, {@code s} and of the port after the host is not known and they are ignored.
 *
 * <p>Anyone can send a data SMS to port 5499, so a message says nothing about who sent it. {@link
 * #isForLine} ties it to the receiving line, and the caller decides when credentials are wanted.
 *
 * <p>This class has no Android dependencies so that it can be tested on a plain JVM.
 */
public final class AdvvmMessage {

  private static final int NATIONAL_NUMBER_LENGTH = 10;

  /**
   * Only hosts under this domain are accepted. Anyone can send a data SMS to port 5499, and the
   * host in it decides where the IMAP credentials are sent. All hosts observed are under this
   * domain, which is also what the servers' certificate covers.
   */
  private static final String REQUIRED_HOST_SUFFIX = ".mvm.att.net";

  /** The only value of {@code S} observed. It accompanied working credentials. */
  private static final String STATE_PROVISIONED = "I";

  private static final String KEY_NUMBER = "m";
  private static final String KEY_PASSWORD = "p";
  private static final String KEY_STATE = "S";
  private static final String KEY_IMAP_PORTS = "i";
  private static final String KEY_USER_NAME = "t";

  private final String host;
  private final Map<String, String> fields;

  private AdvvmMessage(String host, Map<String, String> fields) {
    this.host = host;
    this.fields = fields;
  }

  /**
   * @param body the text of the SMS
   * @return the parsed message, or {@code null} if the text is not in the format above or names a
   *     host outside AT&T's voicemail domain
   */
  @Nullable
  public static AdvvmMessage parse(@Nullable String body) {
    if (body == null) {
      return null;
    }
    int queryStart = body.indexOf('?');
    if (queryStart <= 0) {
      return null;
    }
    String address = body.substring(0, queryStart);
    int portStart = address.indexOf(':');
    String host = portStart == -1 ? address : address.substring(0, portStart);
    if (!isAcceptedHost(host)) {
      return null;
    }

    Map<String, String> fields = new HashMap<>();
    for (String entry : body.substring(queryStart + 1).split("&")) {
      if (entry.isEmpty()) {
        continue;
      }
      int separator = entry.indexOf('=');
      if (separator <= 0) {
        return null;
      }
      String key = entry.substring(0, separator);
      if (!fields.containsKey(key)) {
        fields.put(key, entry.substring(separator + 1));
      }
    }
    return new AdvvmMessage(host, fields);
  }

  private static boolean isAcceptedHost(String host) {
    String lowerCase = host.toLowerCase(Locale.ROOT);
    if (!lowerCase.endsWith(REQUIRED_HOST_SUFFIX)
        || lowerCase.length() == REQUIRED_HOST_SUFFIX.length()) {
      return false;
    }
    for (int i = 0; i < lowerCase.length(); i++) {
      char c = lowerCase.charAt(i);
      boolean allowed = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-' || c == '.';
      if (!allowed) {
        return false;
      }
    }
    return true;
  }

  /** The server named in the message. */
  public String getHost() {
    return host;
  }

  /**
   * Whether the message is about the given line: {@code m} is its number and the IMAP user name,
   * when there is one, contains that number.
   *
   * <p>Credentials for another line would log in to that line's mailbox. Whoever holds another
   * AT&T line has a genuine message of this format, with a host that passes the check above, and
   * could send it here. The server builds the user name around the line's number, so such a
   * message cannot name this line and still carry credentials that work.
   *
   * @param lineNumber the receiving line's number. A leading US country code and punctuation are
   *     ignored.
   * @return {@code false} as well if either number does not have ten digits
   */
  public boolean isForLine(@Nullable String lineNumber) {
    String expected = toNationalNumber(lineNumber);
    if (expected == null || !expected.equals(toNationalNumber(fields.get(KEY_NUMBER)))) {
      return false;
    }
    String userName = fields.get(KEY_USER_NAME);
    return userName == null || userName.isEmpty() || userName.contains(expected);
  }

  /** The ten digits of a US national number, or {@code null} if there are not ten. */
  @Nullable
  private static String toNationalNumber(@Nullable String number) {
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

  /** Whether this is a reply to a provisioning request, as opposed to a mailbox notification. */
  public boolean hasPassword() {
    String password = fields.get(KEY_PASSWORD);
    return password != null && !password.isEmpty();
  }

  /**
   * Translates a provisioning reply into the fields of an OMTP STATUS message, keyed as in {@link
   * OmtpConstants}, so that the common activation code can handle it.
   *
   * @return {@code null} if this message has no password, or if any detail needed to log in is
   *     missing or malformed. A state other than the one observed with working credentials is
   *     reported as {@link OmtpConstants#SUBSCRIBER_UNKNOWN}, which the caller treats as service
   *     not available.
   */
  @Nullable
  public Map<String, String> toStatusFields() {
    if (!hasPassword()) {
      return null;
    }
    String userName = fields.get(KEY_USER_NAME);
    String tlsPort = getImapTlsPort();
    String password =
        AdvvmPasswordCipher.decode(fields.get(KEY_PASSWORD), fields.get(KEY_NUMBER));
    if (userName == null || userName.isEmpty() || tlsPort == null || password == null) {
      return null;
    }

    Map<String, String> status = new HashMap<>();
    status.put(
        OmtpConstants.PROVISIONING_STATUS,
        STATE_PROVISIONED.equals(fields.get(KEY_STATE))
            ? OmtpConstants.SUBSCRIBER_READY
            : OmtpConstants.SUBSCRIBER_UNKNOWN);
    status.put(OmtpConstants.RETURN_CODE, OmtpConstants.SUCCESS);
    status.put(OmtpConstants.SERVER_ADDRESS, host);
    status.put(OmtpConstants.IMAP_PORT, tlsPort);
    status.put(OmtpConstants.IMAP_USER_NAME, userName);
    status.put(OmtpConstants.IMAP_PASSWORD, password);
    return status;
  }

  /** The second port of {@code i=}, which accepts IMAP over implicit TLS. */
  @Nullable
  private String getImapTlsPort() {
    String ports = fields.get(KEY_IMAP_PORTS);
    if (ports == null) {
      return null;
    }
    String[] parts = ports.split("/", -1);
    if (parts.length != 2) {
      return null;
    }
    try {
      int port = Integer.parseInt(parts[1]);
      return port >= 1 && port <= 65535 ? String.valueOf(port) : null;
    } catch (NumberFormatException e) {
      return null;
    }
  }
}

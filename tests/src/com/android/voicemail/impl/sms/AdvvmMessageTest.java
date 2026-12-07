package com.android.voicemail.impl.sms;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.android.voicemail.impl.OmtpConstants;
import java.util.Map;
import org.junit.Test;

/**
 * The fixtures have the shape of messages captured from a live line, with the number and password
 * replaced by made-up values. Runs on a plain JVM as well as on a device.
 */
public final class AdvvmMessageTest {

  // The number is in the range reserved for fiction. ENCODED_PASSWORD is PASSWORD encoded for it.
  private static final String NUMBER = "2065550100";
  private static final String OTHER_NUMBER = "2065550199";
  private static final String PASSWORD = "314159265358979";
  private static final String ENCODED_PASSWORD = "XVRRX1lYV1RdXTU4OTc5";
  private static final String USER = "1:" + NUMBER + ":A:B:C:D:2";

  private static final String PROVISIONING_REPLY =
      "vvm-e12z1.eus2.mvm.att.net:80?f=0&v=900&m="
          + NUMBER
          + "&p="
          + ENCODED_PASSWORD
          + "&P="
          + ENCODED_PASSWORD
          + "&S=I&s=443&i=5143/6143&t="
          + USER;

  private static final String MAILBOX_NOTIFICATION =
      "vvm-e22z2.wus2.mvm.att.net:80?f=0&v=900&m="
          + NUMBER
          + "&p=&S=I&s=443&i=5143/6143&t="
          + USER;

  @Test
  public void provisioningReply_translatesToStatusFields() {
    AdvvmMessage message = AdvvmMessage.parse(PROVISIONING_REPLY);
    assertNotNull(message);
    assertTrue(message.hasPassword());
    assertEquals("vvm-e12z1.eus2.mvm.att.net", message.getHost());

    Map<String, String> status = message.toStatusFields();
    assertNotNull(status);
    assertEquals(OmtpConstants.SUBSCRIBER_READY, status.get(OmtpConstants.PROVISIONING_STATUS));
    assertEquals(OmtpConstants.SUCCESS, status.get(OmtpConstants.RETURN_CODE));
    assertEquals("vvm-e12z1.eus2.mvm.att.net", status.get(OmtpConstants.SERVER_ADDRESS));
    assertEquals("6143", status.get(OmtpConstants.IMAP_PORT));
    assertEquals(USER, status.get(OmtpConstants.IMAP_USER_NAME));
    assertEquals(PASSWORD, status.get(OmtpConstants.IMAP_PASSWORD));
    assertEquals(6, status.size());
  }

  @Test
  public void mailboxNotification_hasNoPasswordAndNoStatus() {
    AdvvmMessage message = AdvvmMessage.parse(MAILBOX_NOTIFICATION);
    assertNotNull(message);
    assertFalse(message.hasPassword());
    assertNull(message.toStatusFields());
  }

  @Test
  public void notificationWithoutPasswordField_isStillANotification() {
    AdvvmMessage message =
        AdvvmMessage.parse("vvm-e41z1.scus.mvm.att.net:80?f=0&m=" + NUMBER + "&S=I");
    assertNotNull(message);
    assertFalse(message.hasPassword());
  }

  @Test
  public void unknownFieldsAreIgnored() {
    AdvvmMessage message = AdvvmMessage.parse(PROVISIONING_REPLY + "&zz=1&future=a=b");
    assertNotNull(message);
    assertNotNull(message.toStatusFields());
  }

  @Test
  public void hostWithoutPortIsAccepted() {
    AdvvmMessage message =
        AdvvmMessage.parse(PROVISIONING_REPLY.replace("att.net:80?", "att.net?"));
    assertNotNull(message);
    assertEquals("vvm-e12z1.eus2.mvm.att.net", message.getHost());
  }

  @Test
  public void unobservedState_isReportedAsUnknownSubscriber() {
    AdvvmMessage message = AdvvmMessage.parse(PROVISIONING_REPLY.replace("&S=I&", "&S=X&"));
    Map<String, String> status = message.toStatusFields();
    assertNotNull(status);
    assertEquals(OmtpConstants.SUBSCRIBER_UNKNOWN, status.get(OmtpConstants.PROVISIONING_STATUS));

    message = AdvvmMessage.parse(PROVISIONING_REPLY.replace("&S=I&", "&"));
    status = message.toStatusFields();
    assertNotNull(status);
    assertEquals(OmtpConstants.SUBSCRIBER_UNKNOWN, status.get(OmtpConstants.PROVISIONING_STATUS));
  }

  @Test
  public void hostsOutsideTheVoicemailDomainAreRejected() {
    String[] hosts = {
      "example.com",
      "mvm.att.net.example.com",
      "evilmvm.att.net",
      ".mvm.att.net",
      "vvm.mobile.att.net",
      "user@x.mvm.att.net",
      "x.mvm.att.net/path",
      "",
    };
    for (String host : hosts) {
      assertNull(
          host, AdvvmMessage.parse(PROVISIONING_REPLY.replace("vvm-e12z1.eus2.mvm.att.net", host)));
    }
  }

  @Test
  public void textThatIsNotAnAdvvmMessageIsRejected() {
    assertNull(AdvvmMessage.parse(null));
    assertNull(AdvvmMessage.parse(""));
    assertNull(AdvvmMessage.parse("vvm-e12z1.eus2.mvm.att.net:80"));
    assertNull(AdvvmMessage.parse("?m=" + NUMBER));
    assertNull(AdvvmMessage.parse("//VVM:STATUS:st=R;rc=0"));
    assertNull(AdvvmMessage.parse("vvm-e12z1.eus2.mvm.att.net:80?novalue&m=" + NUMBER));
    assertNull(AdvvmMessage.parse("vvm-e12z1.eus2.mvm.att.net:80?=x"));
  }

  @Test
  public void incompleteCredentialsGiveNoStatus() {
    // No user name.
    assertNull(statusOf(PROVISIONING_REPLY.replace("&t=" + USER, "")));
    assertNull(statusOf(PROVISIONING_REPLY.replace("&t=" + USER, "&t=")));
    // IMAP ports missing, single, or not a port number.
    assertNull(statusOf(PROVISIONING_REPLY.replace("&i=5143/6143", "")));
    assertNull(statusOf(PROVISIONING_REPLY.replace("&i=5143/6143", "&i=6143")));
    assertNull(statusOf(PROVISIONING_REPLY.replace("&i=5143/6143", "&i=5143/")));
    assertNull(statusOf(PROVISIONING_REPLY.replace("&i=5143/6143", "&i=5143/imap")));
    assertNull(statusOf(PROVISIONING_REPLY.replace("&i=5143/6143", "&i=5143/70000")));
    assertNull(statusOf(PROVISIONING_REPLY.replace("&i=5143/6143", "&i=1/2/3")));
    // Password that does not decode, or no number to decode it with.
    assertNull(statusOf(PROVISIONING_REPLY.replace("&p=" + ENCODED_PASSWORD, "&p=not-base64")));
    assertNull(statusOf(PROVISIONING_REPLY.replace("&m=" + NUMBER, "")));
    assertNull(statusOf(PROVISIONING_REPLY.replace("&m=" + NUMBER, "&m=5550100")));
  }

  @Test
  public void isForLine_acceptsTheLinesOwnMessages() {
    assertTrue(AdvvmMessage.parse(PROVISIONING_REPLY).isForLine(NUMBER));
    assertTrue(AdvvmMessage.parse(MAILBOX_NOTIFICATION).isForLine(NUMBER));
    assertTrue(AdvvmMessage.parse(PROVISIONING_REPLY).isForLine("+1 (206) 555-0100"));
    // A notification without a user name is tied to the line by its number alone.
    assertTrue(
        AdvvmMessage.parse("vvm-e41z1.scus.mvm.att.net:80?f=0&m=" + NUMBER + "&S=I")
            .isForLine(NUMBER));
  }

  @Test
  public void isForLine_rejectsAnotherLinesMessages() {
    // A genuine message for another line, as its holder could send it here.
    assertFalse(AdvvmMessage.parse(PROVISIONING_REPLY).isForLine(OTHER_NUMBER));
    assertFalse(AdvvmMessage.parse(MAILBOX_NOTIFICATION).isForLine(OTHER_NUMBER));
    // The same with only the number field changed to this line's. The user name gives it away.
    String relabelled = PROVISIONING_REPLY.replace("&m=" + NUMBER, "&m=" + OTHER_NUMBER);
    assertFalse(AdvvmMessage.parse(relabelled).isForLine(OTHER_NUMBER));
    // No number field at all.
    String unnumbered = PROVISIONING_REPLY.replace("&m=" + NUMBER, "");
    assertFalse(AdvvmMessage.parse(unnumbered).isForLine(NUMBER));
  }

  @Test
  public void isForLine_rejectsWhenTheLinesNumberIsNotKnown() {
    AdvvmMessage message = AdvvmMessage.parse(PROVISIONING_REPLY);
    assertFalse(message.isForLine(null));
    assertFalse(message.isForLine(""));
    assertFalse(message.isForLine("5550100"));
  }

  @Test
  public void firstOccurrenceOfARepeatedFieldWins() {
    Map<String, String> status = statusOf(PROVISIONING_REPLY + "&t=someone-else&i=1/2");
    assertNotNull(status);
    assertEquals(USER, status.get(OmtpConstants.IMAP_USER_NAME));
    assertEquals("6143", status.get(OmtpConstants.IMAP_PORT));
  }

  private static Map<String, String> statusOf(String body) {
    AdvvmMessage message = AdvvmMessage.parse(body);
    assertNotNull(message);
    return message.toStatusFields();
  }
}

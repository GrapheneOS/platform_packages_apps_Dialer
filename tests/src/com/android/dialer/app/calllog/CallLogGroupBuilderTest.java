/*
 * Copyright (C) 2026 GrapheneOS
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

package com.android.dialer.app.calllog;

import static com.google.common.truth.Truth.assertThat;

import android.content.Context;
import android.database.MatrixCursor;
import android.provider.CallLog.Calls;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.android.dialer.phonenumbercache.CallLogQuery;
import com.android.dialer.phonenumberutil.PhoneNumberHelper;
import java.util.ArrayList;
import java.util.List;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public final class CallLogGroupBuilderTest {

  private static final class RecordingGroupCreator implements CallLogGroupBuilder.GroupCreator {
    final List<String> groups = new ArrayList<>();

    @Override
    public void addGroup(int cursorPosition, int size) {
      groups.add(cursorPosition + ":" + size);
    }

    @Override
    public void setCallbackAction(long rowId, int callbackAction) {}

    @Override
    public void setDayGroup(long rowId, int dayGroup) {}

    @Override
    public void clearDayGroups() {
      groups.clear();
    }
  }

  private Context appContext;
  private RecordingGroupCreator groupCreator;
  private CallLogGroupBuilder builder;

  @Before
  public void setUp() {
    appContext = InstrumentationRegistry.getInstrumentation().getTargetContext();
    groupCreator = new RecordingGroupCreator();
    builder = new CallLogGroupBuilder(appContext, groupCreator);
  }

  @Test
  public void sameRawNumbers_handlesNullInputs() {
    assertThat(PhoneNumberHelper.sameRawNumbers(null, "#123")).isFalse();
    assertThat(PhoneNumberHelper.sameRawNumbers("#123", null)).isFalse();
    assertThat(PhoneNumberHelper.sameRawNumbers(null, null)).isTrue();
    assertThat(PhoneNumberHelper.sameRawNumbers("#123", "#123")).isTrue();
    assertThat(PhoneNumberHelper.sameRawNumbers("123", "#123")).isFalse();
  }

  @Test
  public void equalNumbers_handlesNullWithSpecialCharNumber() {
    assertThat(builder.equalNumbers(null, "#31#5551234")).isFalse();
    assertThat(builder.equalNumbers("#31#5551234", null)).isFalse();
    assertThat(builder.equalNumbers(null, null)).isTrue();
    assertThat(builder.equalNumbers("#31#5551234", "#31#5551234")).isTrue();
    assertThat(builder.equalNumbers("5551234", "#31#5551234")).isFalse();
    assertThat(builder.equalNumbers(null, "alice@example.com")).isFalse();
  }

  @Test
  public void addGroups_doesNotCrashWhenNullNumberPrecedesSpecialCharNumber() {
    String[] projection = CallLogQuery.getProjection();
    MatrixCursor cursor = new MatrixCursor(projection);
    long now = System.currentTimeMillis();

    addCallRow(cursor, 1L, null, now, Calls.INCOMING_TYPE, "", "");
    addCallRow(cursor, 2L, "#31#5551234", now - 1000L, Calls.OUTGOING_TYPE, "", "");
    addCallRow(cursor, 3L, "#31#5551234", now - 2000L, Calls.OUTGOING_TYPE, "", "");
    addCallRow(cursor, 4L, null, now - 3000L, Calls.INCOMING_TYPE, "", "");

    builder.addGroups(cursor);

    assertThat(groupCreator.groups).containsExactly("0:1", "1:2", "3:1").inOrder();
  }

  @Test
  public void addGroups_handlesNullPostDialDigitsAndViaNumber() {
    String[] projection = CallLogQuery.getProjection();
    MatrixCursor cursor = new MatrixCursor(projection);
    long now = System.currentTimeMillis();

    addCallRow(cursor, 1L, "5551234", now, Calls.OUTGOING_TYPE, null, "");
    addCallRow(cursor, 2L, "5551234", now - 1000L, Calls.OUTGOING_TYPE, null, "");
    addCallRow(cursor, 3L, "5551234", now - 2000L, Calls.OUTGOING_TYPE, "", "");
    addCallRow(cursor, 4L, "5551234", now - 3000L, Calls.OUTGOING_TYPE, "", null);
    addCallRow(cursor, 5L, "5551234", now - 4000L, Calls.OUTGOING_TYPE, "", null);

    builder.addGroups(cursor);

    assertThat(groupCreator.groups).containsExactly("0:2", "2:1", "3:2").inOrder();
  }

  private static void addCallRow(
      MatrixCursor cursor,
      long id,
      String number,
      long date,
      int callType,
      String postDialDigits,
      String viaNumber) {
    Object[] row = new Object[cursor.getColumnCount()];
    row[CallLogQuery.ID] = id;
    row[CallLogQuery.NUMBER] = number;
    row[CallLogQuery.DATE] = date;
    row[CallLogQuery.DURATION] = 10L;
    row[CallLogQuery.CALL_TYPE] = callType;
    row[CallLogQuery.FEATURES] = 0;
    row[CallLogQuery.POST_DIAL_DIGITS] = postDialDigits;
    row[CallLogQuery.VIA_NUMBER] = viaNumber;
    cursor.addRow(row);
  }
}

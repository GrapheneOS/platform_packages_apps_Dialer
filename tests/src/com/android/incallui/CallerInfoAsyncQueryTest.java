package com.android.incallui;

import static com.google.common.truth.Truth.assertThat;

import android.app.Instrumentation;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.android.incallui.CallerInfoAsyncQuery.DirectoryQueryCompleteListenerFactory;
import com.android.incallui.CallerInfoAsyncQuery.OnQueryCompleteListener;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public final class CallerInfoAsyncQueryTest {

  private final Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
  private final List<CallerInfo> publishedResults = new ArrayList<>();
  private final List<CallerInfo> completedResults = new ArrayList<>();
  private final OnQueryCompleteListener listener =
      new OnQueryCompleteListener() {
        @Override
        public void onDataLoaded(int token, Object cookie, CallerInfo callerInfo) {
          publishedResults.add(callerInfo);
        }

        @Override
        public void onQueryComplete(int token, Object cookie, CallerInfo callerInfo) {
          completedResults.add(callerInfo);
        }
      };

  @Test
  public void laterMissAndMatchCannotReplaceFirstDirectoryMatch() {
    DirectoryQueryCompleteListenerFactory factory =
        new DirectoryQueryCompleteListenerFactory(instrumentation.getTargetContext(), 3, listener);
    OnQueryCompleteListener first = factory.newListener(10);
    OnQueryCompleteListener second = factory.newListener(11);
    OnQueryCompleteListener third = factory.newListener(12);
    CallerInfo firstMatch = new CallerInfo();
    firstMatch.contactExists = true;
    CallerInfo miss = new CallerInfo();
    CallerInfo laterMatch = new CallerInfo();
    laterMatch.contactExists = true;

    first.onDataLoaded(0, null, firstMatch);
    second.onDataLoaded(0, null, miss);
    third.onDataLoaded(0, null, laterMatch);
    instrumentation.runOnMainSync(
        () -> {
          first.onQueryComplete(0, null, firstMatch);
          second.onQueryComplete(0, null, miss);
          third.onQueryComplete(0, null, laterMatch);
        });

    assertThat(publishedResults).containsExactly(firstMatch);
    assertThat(completedResults).containsExactly(firstMatch);
  }

  @Test
  public void allDirectoryMissesPublishAndCompleteWithLastResult() {
    DirectoryQueryCompleteListenerFactory factory =
        new DirectoryQueryCompleteListenerFactory(instrumentation.getTargetContext(), 2, listener);
    OnQueryCompleteListener first = factory.newListener(10);
    OnQueryCompleteListener second = factory.newListener(11);
    CallerInfo firstMiss = new CallerInfo();
    CallerInfo lastMiss = new CallerInfo();

    first.onDataLoaded(0, null, firstMiss);
    instrumentation.runOnMainSync(() -> first.onQueryComplete(0, null, firstMiss));
    assertThat(publishedResults).isEmpty();
    assertThat(completedResults).isEmpty();

    second.onDataLoaded(0, null, lastMiss);
    instrumentation.runOnMainSync(() -> second.onQueryComplete(0, null, lastMiss));
    assertThat(publishedResults).containsExactly(lastMiss);
    assertThat(completedResults).containsExactly(lastMiss);
  }
}

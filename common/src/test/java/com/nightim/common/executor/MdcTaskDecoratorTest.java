package com.nightim.common.executor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

class MdcTaskDecoratorTest {

  @AfterEach
  void clearMdc() {
    MDC.clear();
  }

  @Test
  void capturesContextAtSubmissionAndRestoresAfterRun() {
    MDC.put("requestId", "req-1");
    AtomicReference<String> observed = new AtomicReference<>();

    Runnable wrapped =
        MdcTaskDecorator.wrap(
            () -> {
              observed.set(MDC.get("requestId"));
              MDC.put("requestId", "changed-in-task");
            });

    MDC.put("requestId", "req-2");
    wrapped.run();

    assertThat(observed).hasValue("req-1");
    assertThat(MDC.get("requestId")).isEqualTo("req-2");
  }

  @Test
  void clearsContextWhenSubmitterHasNoMdc() {
    AtomicReference<String> observed = new AtomicReference<>("not-run");
    Runnable wrapped = MdcTaskDecorator.wrap(() -> observed.set(MDC.get("requestId")));

    MDC.put("requestId", "req-3");
    wrapped.run();

    assertThat(observed.get()).isNull();
    assertThat(MDC.get("requestId")).isEqualTo("req-3");
  }

  @Test
  void invokesErrorCallbackAndSuppressesRuntimeException() {
    AtomicReference<RuntimeException> captured = new AtomicReference<>();

    MdcTaskDecorator.wrap(
            () -> {
              throw new IllegalStateException("boom");
            },
            captured::set)
        .run();

    assertThat(captured.get()).isInstanceOf(IllegalStateException.class).hasMessage("boom");
  }

  @Test
  void errorIsNotCaughtByErrorCallback() {
    AtomicReference<RuntimeException> captured = new AtomicReference<>();

    assertThatThrownBy(
            () ->
                MdcTaskDecorator.wrap(
                        () -> {
                          throw new AssertionError("fatal");
                        },
                        captured::set)
                    .run())
        .isInstanceOf(AssertionError.class);

    assertThat(captured.get()).isNull();
  }
}

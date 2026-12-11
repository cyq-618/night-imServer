package com.nightim.common.executor;

import java.util.Map;
import java.util.function.Consumer;
import org.slf4j.MDC;
import org.springframework.core.task.TaskDecorator;

/** 在异步任务执行期间复制并恢复 MDC，保证 requestId、tenantId 等上下文不丢失。 */
public final class MdcTaskDecorator implements TaskDecorator {

  @Override
  public Runnable decorate(Runnable runnable) {
    return wrap(runnable);
  }

  /** 捕获提交线程的 MDC，任务执行后恢复执行线程原有上下文。 */
  public static Runnable wrap(Runnable runnable) {
    Map<String, String> captured = MDC.getCopyOfContextMap();

    return () -> {
      Map<String, String> previous = MDC.getCopyOfContextMap();
      setContext(captured);
      try {
        runnable.run();
      } finally {
        setContext(previous);
      }
    };
  }

  /** 捕获提交线程的 MDC；任务抛 RuntimeException 时交给回调计数并吞掉，Error 仍向上抛。 */
  public static Runnable wrap(Runnable runnable, Consumer<RuntimeException> errorHandler) {
    Map<String, String> captured = MDC.getCopyOfContextMap();

    return () -> {
      Map<String, String> previous = MDC.getCopyOfContextMap();
      setContext(captured);
      try {
        runnable.run();
      } catch (RuntimeException e) {
        errorHandler.accept(e);
      } finally {
        setContext(previous);
      }
    };
  }

  /** 设置或清空 MDC，避免把上一个任务的上下文带给下一个任务。 */
  private static void setContext(Map<String, String> context) {
    if (context == null || context.isEmpty()) {
      MDC.clear();
    } else {
      MDC.setContextMap(context);
    }
  }
}

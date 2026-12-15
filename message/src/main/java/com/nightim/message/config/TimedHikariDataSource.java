package com.nightim.message.config;

import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.core.instrument.Timer;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.concurrent.TimeUnit;

/** 继承 HikariDataSource 仅在应用侧记录获取连接耗时，不改变连接池行为、事务语义与连接对象。 */
public class TimedHikariDataSource extends HikariDataSource {

  private volatile Timer acquireTimer;

  /** 设置获取连接耗时计时器；为空时不记录。 */
  public void setAcquireTimer(Timer acquireTimer) {
    this.acquireTimer = acquireTimer;
  }

  /** 记录无参 getConnection 的获取耗时。 */
  @Override
  public Connection getConnection() throws SQLException {
    return timed(() -> super.getConnection());
  }

  /** 记录带账号密码 getConnection 的获取耗时。 */
  @Override
  public Connection getConnection(String username, String password) throws SQLException {
    return timed(() -> super.getConnection(username, password));
  }

  /** 统一计时，异常也记录实际等待时间后原样抛出。 */
  private Connection timed(ConnectionSupplier supplier) throws SQLException {
    long start = System.nanoTime();
    try {
      return supplier.get();
    } finally {
      Timer timer = acquireTimer;
      if (timer != null) {
        timer.record(System.nanoTime() - start, TimeUnit.NANOSECONDS);
      }
    }
  }

  /** 获取连接动作，允许抛出 SQLException。 */
  @FunctionalInterface
  private interface ConnectionSupplier {
    Connection get() throws SQLException;
  }
}

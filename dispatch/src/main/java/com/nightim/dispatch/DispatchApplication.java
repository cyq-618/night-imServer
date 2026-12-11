package com.nightim.dispatch;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class DispatchApplication {

  /** 启动 Dispatch 服务。 */
  public static void main(String[] args) {
    SpringApplication.run(DispatchApplication.class, args);
  }
}

package com.nightim.message;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class MessageApplication {

  /** 启动 Message 服务。 */
  public static void main(String[] args) {
    SpringApplication.run(MessageApplication.class, args);
  }
}

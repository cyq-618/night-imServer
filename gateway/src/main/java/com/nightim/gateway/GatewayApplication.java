package com.nightim.gateway;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class GatewayApplication {

  /** 启动 Gateway 应用。 */
  public static void main(String[] args) {
    SpringApplication.run(GatewayApplication.class, args);
  }
}

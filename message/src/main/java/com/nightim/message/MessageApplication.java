package com.nightim.message;

import org.apache.ibatis.annotations.Mapper;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication(scanBasePackages = {"com.nightim.message", "com.nightim.core"})
@MapperScan(
    basePackages = "com.nightim.message",
    annotationClass = Mapper.class,
    sqlSessionFactoryRef = "sqlSessionFactory")
public class MessageApplication {

  /** 启动 Message 服务。 */
  public static void main(String[] args) {
    SpringApplication.run(MessageApplication.class, args);
  }
}

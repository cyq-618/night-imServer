package com.nightim.common.web;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Import;

/** 在 Servlet Web 服务中自动注册统一异常处理与请求链路标识，业务模块无需重复声明。 */
@AutoConfiguration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnClass(name = "org.springframework.web.bind.annotation.RestControllerAdvice")
@Import({GlobalExceptionHandler.class, RequestIdFilter.class})
public class CommonWebAutoConfiguration {}

package com.nightim.gateway.web;

import com.nightim.common.api.ApiResponse;
import com.nightim.common.web.RequestIdFilter;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 最小连通性端点，用于部署冒烟和接口规范验证。不代表正式业务 API。 */
@RestController
@RequestMapping("/api/v1")
public class PingController {

  /** 连通性探针，回显清洗后的请求 ID，不触发鉴权与限流。 */
  @GetMapping("/ping")
  public ApiResponse<String> ping(HttpServletRequest request) {
    return ApiResponse.ok("pong", RequestIdFilter.current(request));
  }
}

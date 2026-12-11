package com.nightim.gateway.web;

import com.nightim.common.api.ApiResponse;
import com.nightim.gateway.auth.AuthContextHolder;
import com.nightim.gateway.web.dto.MeView;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 受保护端点，回显当前 token 解析出的租户身份，用于验证鉴权链路。 */
@RestController
@RequestMapping("/api/v1")
public class MeController {

  /** 回显当前 token 解析出的租户身份，用于验证鉴权链路。 */
  @GetMapping("/me")
  public ApiResponse<MeView> me() {
    return ApiResponse.ok(MeView.from(AuthContextHolder.require()));
  }
}

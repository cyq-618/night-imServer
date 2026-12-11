package com.nightim.gateway.auth;

import com.nightim.common.api.ApiResponse;
import com.nightim.gateway.auth.dto.LoginRequest;
import com.nightim.gateway.auth.dto.LogoutRequest;
import com.nightim.gateway.auth.dto.RefreshTokenRequest;
import com.nightim.gateway.auth.dto.SelectTenantRequest;
import com.nightim.gateway.auth.dto.TokenResponse;
import jakarta.validation.Valid;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

  private final AuthService authService;
  private final JwtService jwtService;

  /** 创建认证控制器。 */
  public AuthController(AuthService authService, JwtService jwtService) {
    this.authService = authService;
    this.jwtService = jwtService;
  }

  /** 账号密码登录；多租户成员返回选择令牌，单租户直接签发 access/refresh token。 */
  @PostMapping("/login")
  public ApiResponse<TokenResponse> login(@Valid @RequestBody LoginRequest request) {
    return ApiResponse.ok(authService.login(request));
  }

  /** 用登录返回的选择令牌换取指定租户的 access/refresh token。 */
  @PostMapping("/select-tenant")
  public ApiResponse<TokenResponse> selectTenant(@Valid @RequestBody SelectTenantRequest request) {
    return ApiResponse.ok(authService.selectTenant(request));
  }

  /** 刷新令牌轮换；旧令牌重放会撤销整个令牌家族。 */
  @PostMapping("/refresh")
  public ApiResponse<TokenResponse> refresh(@Valid @RequestBody RefreshTokenRequest request) {
    return ApiResponse.ok(authService.refresh(request.refreshToken()));
  }

  /** 注销当前刷新令牌对应的会话，幂等。 */
  @PostMapping("/logout")
  public ApiResponse<Void> logout(@Valid @RequestBody LogoutRequest request) {
    authService.logout(request.refreshToken());
    return ApiResponse.<Void>ok(null);
  }

  /** 标准 JWKS 文档，供 Connect 等验签方拉取公钥。 */
  @GetMapping("/jwks")
  public Map<String, Object> jwks() {
    return jwtService.jwks();
  }
}

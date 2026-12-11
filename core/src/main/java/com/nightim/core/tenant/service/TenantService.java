package com.nightim.core.tenant.service;

import com.nightim.common.error.BusinessException;
import com.nightim.core.error.CoreErrorCode;
import com.nightim.core.tenant.dto.TenantView;
import com.nightim.core.tenant.entity.Tenant;
import com.nightim.core.tenant.mapper.TenantMapper;
import org.springframework.stereotype.Service;

@Service
public class TenantService {

  private final TenantMapper tenantMapper;

  /** 创建租户服务。 */
  public TenantService(TenantMapper tenantMapper) {
    this.tenantMapper = tenantMapper;
  }

  /** 按 ID 查租户基本信息；不存在抛租户不存在。 */
  public TenantView getTenant(long tenantId) {
    Tenant tenant = tenantMapper.selectById(tenantId);
    if (tenant == null) {
      throw new BusinessException(CoreErrorCode.TENANT_NOT_FOUND);
    }
    return new TenantView(
        tenant.getId(), tenant.getTenantCode(), tenant.getName(), tenant.getStatus());
  }
}

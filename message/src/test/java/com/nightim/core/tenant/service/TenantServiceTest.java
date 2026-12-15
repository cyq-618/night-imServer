package com.nightim.core.tenant.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.nightim.common.error.BusinessException;
import com.nightim.core.error.CoreErrorCode;
import com.nightim.core.tenant.dto.TenantView;
import com.nightim.core.tenant.entity.Tenant;
import com.nightim.core.tenant.mapper.TenantMapper;
import org.junit.jupiter.api.Test;

class TenantServiceTest {

  private final TenantMapper tenantMapper = mock(TenantMapper.class);
  private final TenantService tenantService = new TenantService(tenantMapper);

  @Test
  void returnsTenantViewWhenFound() {
    Tenant tenant = new Tenant();
    tenant.setId(1L);
    tenant.setTenantCode("acme");
    tenant.setName("Acme");
    tenant.setStatus("ACTIVE");
    when(tenantMapper.selectById(1L)).thenReturn(tenant);

    TenantView view = tenantService.getTenant(1L);

    assertThat(view.id()).isEqualTo(1L);
    assertThat(view.tenantCode()).isEqualTo("acme");
    assertThat(view.name()).isEqualTo("Acme");
    assertThat(view.status()).isEqualTo("ACTIVE");
  }

  @Test
  void throwsWhenTenantMissing() {
    when(tenantMapper.selectById(9L)).thenReturn(null);

    assertThatThrownBy(() -> tenantService.getTenant(9L))
        .isInstanceOf(BusinessException.class)
        .extracting(ex -> ((BusinessException) ex).errorCode())
        .isEqualTo(CoreErrorCode.TENANT_NOT_FOUND);
  }
}

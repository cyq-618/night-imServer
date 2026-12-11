package com.nightim.common.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class RequestIdFilterTest {

  private final RequestIdFilter filter = new RequestIdFilter();

  @AfterEach
  void clearMdc() {
    MDC.clear();
  }

  @Test
  void keepsSafeIncomingRequestId() throws Exception {
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/ping");
    request.addHeader(RequestIdFilter.HEADER, "req-1");
    MockHttpServletResponse response = new MockHttpServletResponse();
    AtomicReference<String> mdcInsideChain = new AtomicReference<>();

    filter.doFilter(
        request, response, (req, res) -> mdcInsideChain.set(MDC.get(RequestIdFilter.MDC_KEY)));

    assertThat(RequestIdFilter.current(request)).isEqualTo("req-1");
    assertThat(response.getHeader(RequestIdFilter.HEADER)).isEqualTo("req-1");
    assertThat(mdcInsideChain.get()).isEqualTo("req-1");
    assertThat(MDC.get(RequestIdFilter.MDC_KEY)).isNull();
  }

  @Test
  void generatesRequestIdWhenMissing() throws Exception {
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/ping");
    MockHttpServletResponse response = new MockHttpServletResponse();
    AtomicReference<String> mdcInsideChain = new AtomicReference<>();

    filter.doFilter(
        request, response, (req, res) -> mdcInsideChain.set(MDC.get(RequestIdFilter.MDC_KEY)));

    String generated = response.getHeader(RequestIdFilter.HEADER);
    assertThat(generated).isNotBlank();
    assertThat(RequestIdFilter.current(request)).isEqualTo(generated);
    assertThat(mdcInsideChain.get()).isEqualTo(generated);
  }

  @Test
  void replacesUnsafeIncomingRequestId() throws Exception {
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/ping");
    request.addHeader(RequestIdFilter.HEADER, "bad id\ninjected");
    MockHttpServletResponse response = new MockHttpServletResponse();

    filter.doFilter(request, response, (req, res) -> {});

    assertThat(response.getHeader(RequestIdFilter.HEADER)).isNotBlank().doesNotContain("injected");
  }
}

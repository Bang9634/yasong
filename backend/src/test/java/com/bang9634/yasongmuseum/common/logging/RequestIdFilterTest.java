package com.bang9634.yasongmuseum.common.logging;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import jakarta.servlet.FilterChain;

class RequestIdFilterTest {
    private static final String UUID_PATTERN =
            "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}";

    private final RequestIdFilter filter = new RequestIdFilter();

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void generatesIdWhenHeaderIsMissing() throws Exception {
        Result result = run(new MockHttpServletRequest("GET", "/api/notices"));

        assertThat(result.idInChain()).matches(UUID_PATTERN);
        assertThat(result.response().getHeader(RequestIdFilter.HEADER)).isEqualTo(result.idInChain());
    }

    @ParameterizedTest
    @ValueSource(strings = {"0123456789abcdef0123456789abcdef", "req-2026.12_27", "abcdefgh"})
    void reusesWellFormedIncomingId(String incoming) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/notices");
        request.addHeader(RequestIdFilter.HEADER, incoming);

        Result result = run(request);

        assertThat(result.idInChain()).isEqualTo(incoming);
        assertThat(result.response().getHeader(RequestIdFilter.HEADER)).isEqualTo(incoming);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "",
        "short",
        "contains space here",
        "line\nbreak-injected",
        "value-with-<angle>-brackets",
        "한글요청아이디입니다",
        "a123456789012345678901234567890123456789012345678901234567890123x"
    })
    void replacesMalformedIncomingId(String incoming) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/notices");
        request.addHeader(RequestIdFilter.HEADER, incoming);

        Result result = run(request);

        assertThat(result.idInChain()).matches(UUID_PATTERN).isNotEqualTo(incoming);
        assertThat(result.response().getHeader(RequestIdFilter.HEADER)).isEqualTo(result.idInChain());
    }

    @Test
    void removesIdFromMdcAfterRequest() throws Exception {
        run(new MockHttpServletRequest("GET", "/api/notices"));

        assertThat(MDC.get(RequestIdFilter.MDC_KEY)).isNull();
    }

    @Test
    void removesIdFromMdcWhenChainThrows() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/notices");
        FilterChain failing = (req, res) -> {
            throw new IllegalStateException("handler failed");
        };

        try {
            filter.doFilter(request, new MockHttpServletResponse(), failing);
        } catch (IllegalStateException expected) {
            // the filter must not swallow handler errors
        }

        assertThat(MDC.get(RequestIdFilter.MDC_KEY)).isNull();
    }

    @Test
    void generatedIdsDifferBetweenRequests() throws Exception {
        String first = run(new MockHttpServletRequest("GET", "/a")).idInChain();
        String second = run(new MockHttpServletRequest("GET", "/b")).idInChain();

        assertThat(first).isNotEqualTo(second);
    }

    private Result run(MockHttpServletRequest request) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<String> seen = new AtomicReference<>();
        filter.doFilter(request, response, (req, res) -> seen.set(MDC.get(RequestIdFilter.MDC_KEY)));
        return new Result(seen.get(), response);
    }

    private record Result(String idInChain, MockHttpServletResponse response) {
    }
}

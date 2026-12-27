package com.bang9634.yasongmuseum.common.validation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import com.bang9634.yasongmuseum.common.exception.GlobalExceptionHandler;
import com.bang9634.yasongmuseum.common.service.TransactionalFileOperations;
import com.bang9634.yasongmuseum.contest.controller.ContestManagementController;
import com.bang9634.yasongmuseum.contest.dto.CreateContestRequest;
import com.bang9634.yasongmuseum.contest.dto.UpdateContestRequest;
import com.bang9634.yasongmuseum.contest.service.ContestService;
import com.bang9634.yasongmuseum.exhibition.controller.ExhibitionManagementController;
import com.bang9634.yasongmuseum.exhibition.dto.UpdateExhibitionRequest;
import com.bang9634.yasongmuseum.exhibition.service.ExhibitionService;
import com.bang9634.yasongmuseum.legal.controller.LegalTermManagementController;
import com.bang9634.yasongmuseum.legal.service.LegalTermService;
import com.bang9634.yasongmuseum.notice.controller.NoticeManagementController;
import com.bang9634.yasongmuseum.notice.dto.UpdateNoticeRequest;
import com.bang9634.yasongmuseum.notice.entity.NoticeCategory;
import com.bang9634.yasongmuseum.notice.entity.NoticeStatus;
import com.bang9634.yasongmuseum.notice.service.NoticeService;
import com.bang9634.yasongmuseum.website.controller.WebsiteManagementController;
import com.bang9634.yasongmuseum.website.entity.WebsiteSettings;
import com.bang9634.yasongmuseum.website.repository.WebsiteSettingsRepository;
import com.bang9634.yasongmuseum.website.service.WebsiteSettingsService;

/**
 * Web-layer checks that management requests are validated with a consistent
 * 400 "Validation Failed" response, and that payloads in the format the
 * frontend sends are still accepted.
 */
class RequestValidationHttpTest {

    private ExhibitionService exhibitionService;
    private ContestService contestService;
    private NoticeService noticeService;
    private LegalTermService legalTermService;
    private WebsiteSettingsRepository settingsRepository;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        exhibitionService = mock(ExhibitionService.class);
        contestService = mock(ContestService.class);
        noticeService = mock(NoticeService.class);
        legalTermService = mock(LegalTermService.class);
        settingsRepository = mock(WebsiteSettingsRepository.class);
        when(settingsRepository.findBySettingKey(any())).thenReturn(Optional.empty());

        WebsiteSettingsService settingsService =
            new WebsiteSettingsService(settingsRepository, mock(TransactionalFileOperations.class));

        mockMvc = MockMvcBuilders.standaloneSetup(
                new ExhibitionManagementController(exhibitionService),
                new ContestManagementController(contestService),
                new NoticeManagementController(noticeService),
                new LegalTermManagementController(legalTermService),
                new WebsiteManagementController(settingsService))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
    }

    private static MockMultipartFile dataPart(String json) {
        return new MockMultipartFile("data", "", MediaType.APPLICATION_JSON_VALUE,
            json.getBytes(StandardCharsets.UTF_8));
    }

    private static MockMultipartFile imagePart() {
        return new MockMultipartFile("image", "poster.png", MediaType.IMAGE_PNG_VALUE, new byte[] {1, 2, 3});
    }

    private static ResultActions expectValidationFailure(ResultActions result, String messagePart)
            throws Exception {
        return result
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.status").value(400))
            .andExpect(jsonPath("$.error").value("Validation Failed"))
            .andExpect(jsonPath("$.message", containsString(messagePart)));
    }

    // Payload shapes copied from useExhibitionEditor / useContestEditor:
    // dates are sent as "<date>T00:00:00" and "<date>T23:59:59".

    private static String exhibitionJson(String start, String end) {
        return """
            {"title":"회고전","location":"제1전시실","description":"설명","type":"MEMORIAL",
             "startDate":"%s","endDate":"%s"}
            """.formatted(start, end);
    }

    private static String contestJson(String url, String start, String end) {
        return """
            {"title":"공모전","location":"야송미술관","host":"야송미술관","description":"설명",
             "announcementUrl":"%s","startDate":"%s","endDate":"%s"}
            """.formatted(url, start, end);
    }

    // ---- exhibitions ----

    @Test
    void exhibitionUpdateInFrontendFormatIsAccepted() throws Exception {
        mockMvc.perform(multipart(HttpMethod.PUT, "/api/management/exhibitions/1")
                .file(dataPart(exhibitionJson("2026-03-01T00:00:00", "2026-03-01T23:59:59"))))
            .andExpect(status().isOk());

        verify(exhibitionService).updateExhibition(eq(1L), any(UpdateExhibitionRequest.class), isNull());
    }

    @Test
    void exhibitionWithEndBeforeStartIsRejected() throws Exception {
        expectValidationFailure(
            mockMvc.perform(multipart(HttpMethod.PUT, "/api/management/exhibitions/1")
                .file(dataPart(exhibitionJson("2026-03-02T00:00:00", "2026-03-01T23:59:59")))),
            "종료일은 시작일보다 빠를 수 없습니다.");
        expectValidationFailure(
            mockMvc.perform(multipart("/api/management/exhibitions")
                .file(dataPart(exhibitionJson("2026-03-02T00:00:00", "2026-03-01T23:59:59")))
                .file(imagePart())),
            "종료일은 시작일보다 빠를 수 없습니다.");

        verifyNoInteractions(exhibitionService);
    }

    @Test
    void malformedDataPartIsRejectedAsBadRequest() throws Exception {
        expectValidationFailure(
            mockMvc.perform(multipart(HttpMethod.PUT, "/api/management/exhibitions/1")
                .file(dataPart(exhibitionJson("not-a-date", "2026-03-01T23:59:59")))),
            "요청 본문의 형식이 올바르지 않습니다.");
        expectValidationFailure(
            mockMvc.perform(multipart(HttpMethod.PUT, "/api/management/exhibitions/1")
                .file(dataPart("{\"title\":"))),
            "요청 본문의 형식이 올바르지 않습니다.");

        verifyNoInteractions(exhibitionService);
    }

    @Test
    void missingDataPartIsRejectedAsBadRequest() throws Exception {
        expectValidationFailure(
            mockMvc.perform(multipart(HttpMethod.PUT, "/api/management/exhibitions/1").file(imagePart())),
            "data");

        verifyNoInteractions(exhibitionService);
    }

    // ---- contests ----

    @Test
    void contestInFrontendFormatIsAccepted() throws Exception {
        String json = contestJson("https://www.example.com/notice?id=1", "2026-03-01T00:00:00", "2026-03-31T23:59:59");

        mockMvc.perform(multipart("/api/management/contests").file(dataPart(json)).file(imagePart()))
            .andExpect(status().isOk());
        mockMvc.perform(multipart(HttpMethod.PUT, "/api/management/contests/5").file(dataPart(json)))
            .andExpect(status().isOk());

        verify(contestService).createContest(any(CreateContestRequest.class), any());
        ArgumentCaptor<UpdateContestRequest> captor = ArgumentCaptor.forClass(UpdateContestRequest.class);
        verify(contestService).updateContest(eq(5L), captor.capture(), isNull());
        assertThat(captor.getValue().getAnnouncementUrl())
            .isEqualTo("https://www.example.com/notice?id=1");
    }

    @ParameterizedTest
    @ValueSource(strings = {"javascript:alert(1)", "ftp://example.com", "www.example.com"})
    void contestWithNonHttpAnnouncementUrlIsRejected(String url) throws Exception {
        expectValidationFailure(
            mockMvc.perform(multipart(HttpMethod.PUT, "/api/management/contests/5")
                .file(dataPart(contestJson(url, "2026-03-01T00:00:00", "2026-03-31T23:59:59")))),
            "공고 URL은 http:// 또는 https://로 시작하는 1000자 이하의 주소여야 합니다.");

        verifyNoInteractions(contestService);
    }

    @Test
    void contestWithEndBeforeStartIsRejected() throws Exception {
        expectValidationFailure(
            mockMvc.perform(multipart("/api/management/contests")
                .file(dataPart(contestJson("https://example.com", "2026-03-31T00:00:00", "2026-03-01T23:59:59")))
                .file(imagePart())),
            "종료일은 시작일보다 빠를 수 없습니다.");

        verifyNoInteractions(contestService);
    }

    // ---- notices ----

    @Test
    void noticeUpdateInFrontendFormatIsAccepted() throws Exception {
        mockMvc.perform(put("/api/management/notices/3")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"title":"제목","content":"<p>내용</p>","category":"GENERAL",
                     "isPinned":false,"status":"PUBLISHED"}
                    """))
            .andExpect(status().isOk());

        ArgumentCaptor<UpdateNoticeRequest> captor = ArgumentCaptor.forClass(UpdateNoticeRequest.class);
        verify(noticeService).updateNotice(eq(3L), captor.capture());
        assertThat(captor.getValue().getCategory()).isEqualTo(NoticeCategory.GENERAL);
        assertThat(captor.getValue().getStatus()).isEqualTo(NoticeStatus.PUBLISHED);
    }

    @Test
    void noticeUpdateWithoutOptionalFieldsIsAccepted() throws Exception {
        mockMvc.perform(put("/api/management/notices/3")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"title\":\"제목\",\"content\":\"<p>내용</p>\",\"category\":\"GENERAL\"}"))
            .andExpect(status().isOk());

        verify(noticeService).updateNotice(eq(3L), any(UpdateNoticeRequest.class));
    }

    @Test
    void noticeUpdateWithoutContentOrCategoryIsRejected() throws Exception {
        expectValidationFailure(
            mockMvc.perform(put("/api/management/notices/3")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"title\":\"제목\"}")),
            "내용은 필수입니다.")
            .andExpect(jsonPath("$.message", containsString("카테고리는 필수입니다.")));

        verify(noticeService, never()).updateNotice(any(), any());
    }

    @Test
    void noticeWithUnknownCategoryIsRejectedAsBadRequest() throws Exception {
        expectValidationFailure(
            mockMvc.perform(put("/api/management/notices/3")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"title\":\"제목\",\"content\":\"내용\",\"category\":\"UNKNOWN\"}")),
            "요청 본문의 형식이 올바르지 않습니다.");

        verifyNoInteractions(noticeService);
    }

    // ---- legal terms ----

    @Test
    void legalTermWithEndBeforeStartIsRejected() throws Exception {
        expectValidationFailure(
            mockMvc.perform(post("/api/management/legal")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"type":"PRIVACY_POLICY","version":"1.0","content":"내용",
                     "startDate":"2026-03-02T00:00:00","endDate":"2026-03-01T00:00:00"}
                    """)),
            "종료일은 시작일보다 빠를 수 없습니다.");

        verifyNoInteractions(legalTermService);
    }

    // ---- website settings ----

    private ResultActions putSetting(String key, String value) throws Exception {
        return mockMvc.perform(put("/api/management/website/" + key)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"value\":\"" + value + "\"}"));
    }

    @Test
    void footerLinkAcceptsHttpUrlAndEmptyPlaceholder() throws Exception {
        putSetting("footer_instagram_url", "https://instagram.com/museum").andExpect(status().isOk());
        putSetting("footer_kakao_url", "-").andExpect(status().isOk());

        verify(settingsRepository, times(2)).save(any(WebsiteSettings.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {"javascript:alert(1)", "instagram.com/museum", "data:text/html,x"})
    void footerLinkRejectsNonHttpValues(String value) throws Exception {
        expectValidationFailure(putSetting("footer_youtube_url", value), "URL은 http:// 또는 https://");

        verify(settingsRepository, never()).save(any());
    }

    @Test
    void plainTextSettingsAreNotTreatedAsUrls() throws Exception {
        putSetting("footer_phone", "054-000-0000").andExpect(status().isOk());
        putSetting("footer_facebook_enabled", "false").andExpect(status().isOk());
    }

    @Test
    void imageSettingsCannotBeChangedAsText() throws Exception {
        expectValidationFailure(putSetting("hero_image_url", "/uploads/other.png"), "이미지 설정은 이미지 업로드로만");

        verify(settingsRepository, never()).save(any());
    }

    @Test
    void settingKeyLongerThanColumnIsRejected() throws Exception {
        expectValidationFailure(putSetting("k".repeat(101), "value"), "설정 키는");

        verify(settingsRepository, never()).save(any());
    }

    @Test
    void blankSettingValueIsRejected() throws Exception {
        expectValidationFailure(putSetting("footer_phone", ""), "설정 값은 필수입니다.");
    }
}

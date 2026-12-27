package com.bang9634.yasongmuseum.common.validation;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import java.util.Set;
import java.util.stream.Collectors;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.bang9634.yasongmuseum.auth.dto.SignupRequest;
import com.bang9634.yasongmuseum.collection.dto.UpdateCollectionRequest;
import com.bang9634.yasongmuseum.contest.dto.CreateContestRequest;
import com.bang9634.yasongmuseum.contest.dto.UpdateContestRequest;
import com.bang9634.yasongmuseum.exhibition.dto.CreateExhibitionRequest;
import com.bang9634.yasongmuseum.exhibition.dto.UpdateExhibitionRequest;
import com.bang9634.yasongmuseum.exhibition.entity.ExhibitionType;
import com.bang9634.yasongmuseum.legal.dto.UpdateLegalTermRequest;
import com.bang9634.yasongmuseum.notice.dto.UpdateNoticeRequest;
import com.bang9634.yasongmuseum.notice.entity.NoticeCategory;
import com.bang9634.yasongmuseum.updatelog.dto.UpdateUpdateLogRequest;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;

/**
 * Bean Validation rules on request DTOs: date order, URL format and
 * length limits that match the database columns.
 */
class RequestConstraintTest {

    private static final LocalDateTime START = LocalDateTime.of(2026, 3, 1, 0, 0);
    private static final LocalDateTime SAME_DAY_END = LocalDateTime.of(2026, 3, 1, 23, 59, 59);

    private static ValidatorFactory factory;
    private static Validator validator;

    @BeforeAll
    static void createValidator() {
        factory = Validation.buildDefaultValidatorFactory();
        validator = factory.getValidator();
    }

    @AfterAll
    static void closeValidator() {
        factory.close();
    }

    private static Set<String> invalidFields(Object request) {
        return validator.validate(request).stream()
            .map(ConstraintViolation::getPropertyPath)
            .map(Object::toString)
            .collect(Collectors.toSet());
    }

    private static UpdateContestRequest contest(String url, LocalDateTime start, LocalDateTime end) {
        return UpdateContestRequest.builder()
            .title("공모전")
            .location("서울")
            .host("야송미술관")
            .description("설명")
            .announcementUrl(url)
            .startDate(start)
            .endDate(end)
            .build();
    }

    private static UpdateExhibitionRequest exhibition(String title, LocalDateTime start, LocalDateTime end) {
        return new UpdateExhibitionRequest(title, "전시실", "설명", ExhibitionType.MEMORIAL, start, end);
    }

    // ---- date order ----

    @Test
    void acceptsEndDateOnOrAfterStartDate() {
        assertThat(invalidFields(exhibition("전시", START, SAME_DAY_END))).isEmpty();
        assertThat(invalidFields(exhibition("전시", START, START))).isEmpty();
        assertThat(invalidFields(contest("https://example.com", START, SAME_DAY_END))).isEmpty();
    }

    @Test
    void rejectsEndDateBeforeStartDateOnEndDateField() {
        LocalDateTime before = START.minusSeconds(1);

        assertThat(invalidFields(exhibition("전시", START, before))).containsExactly("endDate");
        assertThat(invalidFields(new CreateExhibitionRequest(
            "전시", "전시실", "설명", ExhibitionType.MEMORIAL, START, before))).containsExactly("endDate");
        assertThat(invalidFields(contest("https://example.com", START, before))).containsExactly("endDate");
        assertThat(invalidFields(CreateContestRequest.builder()
            .title("공모전").location("서울").host("주최").description("설명")
            .announcementUrl("https://example.com").startDate(START).endDate(before)
            .build())).containsExactly("endDate");
    }

    @Test
    void reportsOnlyMissingDateWhenOneDateIsNull() {
        assertThat(invalidFields(exhibition("전시", START, null))).containsExactly("endDate");
        assertThat(invalidFields(exhibition("전시", null, START))).containsExactly("startDate");
    }

    @Test
    void legalTermAllowsOpenEndButNotReversedRange() {
        UpdateLegalTermRequest openEnded = UpdateLegalTermRequest.builder()
            .version("1.0").content("내용").startDate(START).endDate(null).build();
        UpdateLegalTermRequest reversed = UpdateLegalTermRequest.builder()
            .version("1.0").content("내용").startDate(START).endDate(START.minusDays(1)).build();

        assertThat(invalidFields(openEnded)).isEmpty();
        assertThat(invalidFields(reversed)).containsExactly("endDate");
    }

    // ---- URLs ----

    @ParameterizedTest
    @ValueSource(strings = {
        "https://example.com",
        "http://example.com/path?a=1&b=2#top",
        "HTTPS://Example.com",
        "https://www.yasong.or.kr/board/view.do?id=10",
        "https://example.com:8443/공모전",
        "http://localhost:5173/x",
        "http://[::1]:8080/",
    })
    void acceptsHttpAndHttpsUrls(String url) {
        assertThat(invalidFields(contest(url, START, SAME_DAY_END))).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "javascript:alert(1)",
        "data:text/html,hello",
        "ftp://example.com/file",
        "//example.com",
        "example.com",
        "/relative/path",
        "https://",
        "https:///path",
        "https://:443/path",
        "https://user@/path",
        "https://example.com/a b",
        " https://example.com",
        "https://example.com\n",
        "https://exa\tmple.com",
    })
    void rejectsOtherSchemesAndMalformedUrls(String url) {
        assertThat(invalidFields(contest(url, START, SAME_DAY_END))).containsExactly("announcementUrl");
    }

    @Test
    void urlLengthMatchesColumnSize() {
        String prefix = "https://example.com/";
        String atLimit = prefix + "a".repeat(HttpUrls.MAX_LENGTH - prefix.length());
        String overLimit = atLimit + "a";

        assertThat(atLimit).hasSize(1000);
        assertThat(invalidFields(contest(atLimit, START, SAME_DAY_END))).isEmpty();
        assertThat(invalidFields(contest(overLimit, START, SAME_DAY_END))).containsExactly("announcementUrl");
    }

    @Test
    void requiredUrlStillRejectsBlank() {
        assertThat(invalidFields(contest("", START, SAME_DAY_END))).containsExactly("announcementUrl");
        assertThat(invalidFields(contest(null, START, SAME_DAY_END))).containsExactly("announcementUrl");
    }

    // ---- lengths ----

    @Test
    void stringLimitsMatchColumnSizes() {
        assertThat(invalidFields(exhibition("가".repeat(200), START, START))).isEmpty();
        assertThat(invalidFields(exhibition("가".repeat(201), START, START))).containsExactly("title");

        UpdateContestRequest longHost = contest("https://example.com", START, START);
        longHost.setHost("a".repeat(1001));
        assertThat(invalidFields(longHost)).containsExactly("host");

        UpdateCollectionRequest collection = new UpdateCollectionRequest(
            "작품", "y".repeat(101), "s".repeat(101), "설명", "a".repeat(201), null);
        assertThat(invalidFields(collection)).containsExactlyInAnyOrder("year", "size", "artist");

        UpdateUpdateLogRequest updateLog = UpdateUpdateLogRequest.builder()
            .title("t".repeat(201)).version("v".repeat(51))
            .updateDate(START.toLocalDate()).content("내용").build();
        assertThat(invalidFields(updateLog)).containsExactlyInAnyOrder("title", "version");

        SignupRequest signup = new SignupRequest();
        signup.setEmail("a".repeat(95) + "@x.com");
        signup.setUsername("u".repeat(51));
        signup.setPassword("p".repeat(129));
        signup.setName("n".repeat(51));
        assertThat(invalidFields(signup)).containsExactlyInAnyOrder("email", "username", "password", "name");
    }

    @Test
    void textColumnLimitCountsUtf8Bytes() {
        // Hangul syllables take 3 bytes in UTF-8: 21,845 * 3 = 65,535 bytes.
        String atLimit = "가".repeat(21_845);
        String overLimit = atLimit + "a";

        UpdateNoticeRequest notice = new UpdateNoticeRequest();
        notice.setTitle("제목");
        notice.setCategory(NoticeCategory.GENERAL);
        notice.setContent(atLimit);
        assertThat(invalidFields(notice)).isEmpty();

        notice.setContent(overLimit);
        assertThat(invalidFields(notice)).containsExactly("content");

        assertThat(MaxUtf8BytesValidator.utf8Length("aé가😀")).isEqualTo(1 + 2 + 3 + 4);
    }

    // ---- notice update ----

    @Test
    void noticeUpdateRequiresTitleContentAndCategoryButNotPinnedOrStatus() {
        UpdateNoticeRequest empty = new UpdateNoticeRequest();
        assertThat(invalidFields(empty)).containsExactlyInAnyOrder("title", "content", "category");

        UpdateNoticeRequest minimal = new UpdateNoticeRequest();
        minimal.setTitle("제목");
        minimal.setContent("<p>내용</p>");
        minimal.setCategory(NoticeCategory.GENERAL);
        assertThat(invalidFields(minimal)).isEmpty();
    }
}

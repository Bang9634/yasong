package com.bang9634.yasongmuseum.common.validation;

import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import com.bang9634.yasongmuseum.collection.controller.CollectionController;
import com.bang9634.yasongmuseum.collection.service.CollectionService;
import com.bang9634.yasongmuseum.common.exception.GlobalExceptionHandler;
import com.bang9634.yasongmuseum.contest.controller.ContestController;
import com.bang9634.yasongmuseum.contest.controller.ContestManagementController;
import com.bang9634.yasongmuseum.contest.service.ContestService;
import com.bang9634.yasongmuseum.exhibition.controller.ExhibitionController;
import com.bang9634.yasongmuseum.exhibition.service.ExhibitionService;
import com.bang9634.yasongmuseum.notice.controller.NoticeController;
import com.bang9634.yasongmuseum.notice.controller.NoticeManagementController;
import com.bang9634.yasongmuseum.notice.service.NoticeService;
import com.bang9634.yasongmuseum.photo.controller.PhotoController;
import com.bang9634.yasongmuseum.photo.service.PhotoService;
import com.bang9634.yasongmuseum.updatelog.controller.UpdateLogController;
import com.bang9634.yasongmuseum.updatelog.controller.UpdateLogManagementController;
import com.bang9634.yasongmuseum.updatelog.service.UpdateLogService;

/**
 * Web-layer checks that list endpoints validate page, limit and count parameters.
 */
class PaginationParameterValidationTest {

    private CollectionService collectionService;
    private NoticeService noticeService;
    private ExhibitionService exhibitionService;
    private UpdateLogService updateLogService;
    private ContestService contestService;
    private PhotoService photoService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        collectionService = mock(CollectionService.class);
        noticeService = mock(NoticeService.class);
        exhibitionService = mock(ExhibitionService.class);
        updateLogService = mock(UpdateLogService.class);
        contestService = mock(ContestService.class);
        photoService = mock(PhotoService.class);

        mockMvc = MockMvcBuilders.standaloneSetup(
                new CollectionController(collectionService),
                new NoticeController(noticeService),
                new NoticeManagementController(noticeService),
                new ExhibitionController(exhibitionService),
                new UpdateLogController(updateLogService),
                new UpdateLogManagementController(updateLogService),
                new ContestController(contestService),
                new ContestManagementController(contestService),
                new PhotoController(photoService))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
    }

    static Stream<Arguments> listEndpoints() {
        return Stream.of(
            Arguments.of("/api/collections", 100),
            Arguments.of("/api/notices", 1000),
            Arguments.of("/api/management/notices", 100),
            Arguments.of("/api/exhibitions", 100),
            Arguments.of("/api/updates", 100),
            Arguments.of("/api/management/updates", 100),
            Arguments.of("/api/contests", 100),
            Arguments.of("/api/management/contests", 100),
            Arguments.of("/api/photos", 100));
    }

    @ParameterizedTest
    @MethodSource("listEndpoints")
    void acceptsDefaultsAndTheMaximumLimit(String path, int maxLimit) throws Exception {
        mockMvc.perform(get(path)).andExpect(status().isOk());
        mockMvc.perform(get(path).param("page", "1").param("limit", String.valueOf(maxLimit)))
            .andExpect(status().isOk());
    }

    @ParameterizedTest
    @MethodSource("listEndpoints")
    void rejectsLimitAboveTheMaximum(String path, int maxLimit) throws Exception {
        mockMvc.perform(get(path).param("limit", String.valueOf(maxLimit + 1)))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.status").value(400))
            .andExpect(jsonPath("$.error").value("Validation Failed"))
            .andExpect(jsonPath("$.message").value("limit은 " + maxLimit + " 이하여야 합니다."))
            .andExpect(jsonPath("$.path").value(path));
    }

    @ParameterizedTest
    @MethodSource("listEndpoints")
    void rejectsNonPositiveLimit(String path, int maxLimit) throws Exception {
        for (String limit : new String[] {"0", "-1"}) {
            mockMvc.perform(get(path).param("limit", limit))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("limit은 1 이상이어야 합니다."));
        }
    }

    @ParameterizedTest
    @MethodSource("listEndpoints")
    void rejectsPageBelowOne(String path, int maxLimit) throws Exception {
        for (String page : new String[] {"0", "-1"}) {
            mockMvc.perform(get(path).param("page", page))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("page는 1 이상이어야 합니다."));
        }
    }

    @ParameterizedTest
    @MethodSource("listEndpoints")
    void acceptsMaximumPageAndRejectsLargerPages(String path, int maxLimit) throws Exception {
        mockMvc.perform(get(path).param("page", "100000").param("limit", String.valueOf(maxLimit)))
            .andExpect(status().isOk());
        for (String page : new String[] {"100001", "21474838", "2147483647"}) {
            mockMvc.perform(get(path).param("page", page).param("limit", String.valueOf(maxLimit)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("Validation Failed"))
                .andExpect(jsonPath("$.message").value("page는 100000 이하여야 합니다."));
        }
    }

    @ParameterizedTest
    @MethodSource("listEndpoints")
    void rejectsNonNumericPage(String path, int maxLimit) throws Exception {
        mockMvc.perform(get(path).param("page", "abc"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.error").value("Validation Failed"))
            .andExpect(jsonPath("$.message", containsString("page")));
    }

    @Test
    void defaultsAreForwardedUnchanged() throws Exception {
        mockMvc.perform(get("/api/collections")).andExpect(status().isOk());
        verify(collectionService).getCollections(1, 10, null, null, null);

        mockMvc.perform(get("/api/photos")).andExpect(status().isOk());
        verify(photoService).getPhotos(1, 12, null);

        mockMvc.perform(get("/api/collections/random")).andExpect(status().isOk());
        verify(collectionService).getRandomCollections(5, null);
    }

    @Test
    void rejectedRequestsDoNotReachTheService() throws Exception {
        mockMvc.perform(get("/api/notices").param("limit", "1001"))
            .andExpect(status().isBadRequest());
        verifyNoInteractions(noticeService);
    }

    @Test
    void randomCountAcceptsOneToTwenty() throws Exception {
        mockMvc.perform(get("/api/collections/random").param("count", "1")).andExpect(status().isOk());
        mockMvc.perform(get("/api/collections/random").param("count", "20")).andExpect(status().isOk());
        verify(collectionService).getRandomCollections(1, null);
        verify(collectionService).getRandomCollections(20, null);
    }

    @Test
    void randomCountOutsideOneToTwentyIsRejected() throws Exception {
        mockMvc.perform(get("/api/collections/random").param("count", "0"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.message").value("count는 1 이상이어야 합니다."));
        mockMvc.perform(get("/api/collections/random").param("count", "-5"))
            .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/collections/random").param("count", "21"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.message").value("count는 20 이하여야 합니다."));
        verify(collectionService, never()).getRandomCollections(anyInt(), any());
    }
}

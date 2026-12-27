package com.bang9634.yasongmuseum.notice.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import com.bang9634.yasongmuseum.common.service.FileStorageService;
import com.bang9634.yasongmuseum.common.service.TransactionalFileOperations;
import com.bang9634.yasongmuseum.notice.dto.CreateNoticeRequest;
import com.bang9634.yasongmuseum.notice.dto.UpdateNoticeRequest;
import com.bang9634.yasongmuseum.notice.entity.Notice;
import com.bang9634.yasongmuseum.notice.entity.NoticeCategory;
import com.bang9634.yasongmuseum.notice.entity.NoticeStatus;
import com.bang9634.yasongmuseum.notice.repository.NoticeAttachmentRepository;
import com.bang9634.yasongmuseum.notice.repository.NoticeRepository;
import com.bang9634.yasongmuseum.user.entity.User;
import com.bang9634.yasongmuseum.user.repository.UserRepository;

/**
 * Field mapping for notice creation and update.
 */
class NoticeServiceUpdateTest {

    private NoticeRepository noticeRepository;
    private UserRepository userRepository;
    private NoticeService service;
    private User author;

    @BeforeEach
    void setUp() {
        noticeRepository = mock(NoticeRepository.class);
        userRepository = mock(UserRepository.class);
        service = new NoticeService(
            noticeRepository,
            userRepository,
            mock(NoticeAttachmentRepository.class),
            mock(FileStorageService.class),
            mock(TransactionalFileOperations.class));
        author = new User();
        author.setId(7L);
        author.setName("관리자");
        when(noticeRepository.save(any(Notice.class))).thenAnswer(invocation -> invocation.getArgument(0));
    }

    private Notice existing() {
        Notice notice = Notice.builder()
            .title("기존 제목")
            .content("<p>기존 내용</p>")
            .category(NoticeCategory.GENERAL)
            .isPinned(true)
            .status(NoticeStatus.HIDDEN)
            .viewCount(3)
            .author(author)
            .build();
        notice.setId(1L);
        when(noticeRepository.findById(1L)).thenReturn(Optional.of(notice));
        return notice;
    }

    private static UpdateNoticeRequest update(Boolean isPinned, NoticeStatus status) {
        UpdateNoticeRequest request = new UpdateNoticeRequest();
        request.setTitle("새 제목");
        request.setContent("<p>새 내용</p>");
        request.setCategory(NoticeCategory.EXHIBITION);
        request.setIsPinned(isPinned);
        request.setStatus(status);
        return request;
    }

    @Test
    void updateAppliesAllFieldsTheEditorSends() {
        Notice notice = existing();

        service.updateNotice(1L, update(false, NoticeStatus.PUBLISHED));

        assertThat(notice.getTitle()).isEqualTo("새 제목");
        assertThat(notice.getContent()).isEqualTo("<p>새 내용</p>");
        assertThat(notice.getCategory()).isEqualTo(NoticeCategory.EXHIBITION);
        assertThat(notice.getIsPinned()).isFalse();
        assertThat(notice.getStatus()).isEqualTo(NoticeStatus.PUBLISHED);
    }

    @Test
    void updateKeepsPinnedAndStatusWhenOmitted() {
        Notice notice = existing();

        service.updateNotice(1L, update(null, null));

        assertThat(notice.getTitle()).isEqualTo("새 제목");
        assertThat(notice.getContent()).isEqualTo("<p>새 내용</p>");
        assertThat(notice.getIsPinned()).isTrue();
        assertThat(notice.getStatus()).isEqualTo(NoticeStatus.HIDDEN);
    }

    @Test
    void createUsesDefaultsForExplicitNullPinnedAndStatus() {
        when(userRepository.findByUsername("admin")).thenReturn(Optional.of(author));
        CreateNoticeRequest request = new CreateNoticeRequest();
        request.setTitle("제목");
        request.setContent("<p>내용</p>");
        request.setCategory(NoticeCategory.GENERAL);
        request.setIsPinned(null);
        request.setStatus(null);

        service.createNotice(request, "admin");

        ArgumentCaptor<Notice> saved = ArgumentCaptor.forClass(Notice.class);
        verify(noticeRepository).save(saved.capture());
        assertThat(saved.getValue().getIsPinned()).isFalse();
        assertThat(saved.getValue().getStatus()).isEqualTo(NoticeStatus.PUBLISHED);
    }
}

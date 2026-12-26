package com.bang9634.yasongmuseum.common.controller;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import com.bang9634.yasongmuseum.common.service.UploadStoragePaths;
import com.bang9634.yasongmuseum.contest.entity.Contest;
import com.bang9634.yasongmuseum.contest.entity.ContestAttachment;
import com.bang9634.yasongmuseum.contest.repository.ContestAttachmentRepository;
import com.bang9634.yasongmuseum.contest.repository.ContestRepository;
import com.bang9634.yasongmuseum.notice.entity.Notice;
import com.bang9634.yasongmuseum.notice.entity.NoticeAttachment;
import com.bang9634.yasongmuseum.notice.exception.NoticeNotFoundException;
import com.bang9634.yasongmuseum.notice.repository.NoticeAttachmentRepository;
import com.bang9634.yasongmuseum.notice.repository.NoticeRepository;
import com.bang9634.yasongmuseum.user.entity.UserRole;

class FileDownloadControllerTest {
    private static final byte[] EXPECTED = "download from configured storage".getBytes();

    @TempDir
    Path root;

    NoticeAttachmentRepository noticeAttachments = mock(NoticeAttachmentRepository.class);
    ContestAttachmentRepository contestAttachments = mock(ContestAttachmentRepository.class);
    NoticeRepository notices = mock(NoticeRepository.class);
    ContestRepository contests = mock(ContestRepository.class);
    FileDownloadController controller;

    @BeforeEach
    void setUp() throws Exception {
        Files.createDirectories(root.resolve("notices"));
        Files.write(root.resolve("notices/guide.pdf"), EXPECTED);
        controller = new FileDownloadController(noticeAttachments, contestAttachments, notices, contests,
            new UploadStoragePaths(root.toString()));
    }

    @Test
    void bothAttachmentTypesReadTheConfiguredStorageRoot() throws Exception {
        givenNoticeAttachment(1L, 10L, "/uploads/notices/guide.pdf");
        when(notices.findVisibleNoticeById(10L)).thenReturn(Optional.of(notice(10L)));
        givenContestAttachment(2L, 20L);
        when(contests.findById(20L)).thenReturn(Optional.of(contest(20L)));

        try (var notice = controller.downloadAttachment(1L, null).getBody().getInputStream();
             var contest = controller.downloadContestAttachment(2L).getBody().getInputStream()) {
            assertArrayEquals(EXPECTED, notice.readAllBytes());
            assertArrayEquals(EXPECTED, contest.readAllBytes());
        }
    }

    @Test
    void anAttachmentCannotReadOutsideUploads() {
        givenNoticeAttachment(1L, 10L, "/uploads/../private.key");
        when(notices.findVisibleNoticeById(10L)).thenReturn(Optional.of(notice(10L)));
        assertThrows(NoticeNotFoundException.class, () -> controller.downloadAttachment(1L, null));
    }

    @Test
    void noticeAttachmentIsNotServedWhenTheNoticeIsNotPubliclyVisible() {
        givenNoticeAttachment(1L, 10L, "/uploads/notices/guide.pdf");
        when(notices.findVisibleNoticeById(10L)).thenReturn(Optional.empty());
        when(notices.findNoticeById(10L)).thenReturn(Optional.of(notice(10L)));
        when(noticeAttachments.findById(99L)).thenReturn(Optional.empty());

        var hidden = assertThrows(NoticeNotFoundException.class, () -> controller.downloadAttachment(1L, null));
        var anonymous = assertThrows(NoticeNotFoundException.class,
            () -> controller.downloadAttachment(1L, anonymous()));
        var user = assertThrows(NoticeNotFoundException.class,
            () -> controller.downloadAttachment(1L, withRole(UserRole.USER)));
        var missing = assertThrows(NoticeNotFoundException.class, () -> controller.downloadAttachment(99L, null));

        assertEquals(missing.getMessage(), hidden.getMessage());
        assertEquals(missing.getMessage(), anonymous.getMessage());
        assertEquals(missing.getMessage(), user.getMessage());
        assertEquals(missing.getStatus(), hidden.getStatus());
    }

    @Test
    void contentManagersReadAttachmentsOfNoticesThatAreNotDeleted() throws Exception {
        givenNoticeAttachment(1L, 10L, "/uploads/notices/guide.pdf");
        when(notices.findVisibleNoticeById(10L)).thenReturn(Optional.empty());
        when(notices.findNoticeById(10L)).thenReturn(Optional.of(notice(10L)));

        for (UserRole role : List.of(UserRole.MANAGER, UserRole.ADMIN)) {
            try (var body = controller.downloadAttachment(1L, withRole(role)).getBody().getInputStream()) {
                assertArrayEquals(EXPECTED, body.readAllBytes());
            }
        }
    }

    @Test
    void contentManagersDoNotReadAttachmentsOfDeletedNotices() {
        givenNoticeAttachment(1L, 10L, "/uploads/notices/guide.pdf");
        when(notices.findVisibleNoticeById(10L)).thenReturn(Optional.empty());
        when(notices.findNoticeById(10L)).thenReturn(Optional.empty());

        assertThrows(NoticeNotFoundException.class, () -> controller.downloadAttachment(1L, withRole(UserRole.ADMIN)));
    }

    @Test
    void attachmentWithoutAParentIsNotServed() {
        when(noticeAttachments.findById(1L)).thenReturn(Optional.of(NoticeAttachment.builder()
            .fileUrl("/uploads/notices/guide.pdf").fileName("guide.pdf").contentType("application/pdf").fileSize(1L).build()));
        assertThrows(NoticeNotFoundException.class, () -> controller.downloadAttachment(1L, withRole(UserRole.ADMIN)));
    }

    @Test
    void contestAttachmentIsNotServedWhenTheContestIsGone() {
        givenContestAttachment(2L, 20L);
        when(contests.findById(20L)).thenReturn(Optional.empty());
        assertThrows(NoticeNotFoundException.class, () -> controller.downloadContestAttachment(2L));
    }

    private void givenNoticeAttachment(Long id, Long noticeId, String fileUrl) {
        when(noticeAttachments.findById(id)).thenReturn(Optional.of(NoticeAttachment.builder()
            .notice(notice(noticeId)).fileUrl(fileUrl).fileName("guide.pdf").contentType("application/pdf")
            .fileSize((long) EXPECTED.length).build()));
    }

    private void givenContestAttachment(Long id, Long contestId) {
        when(contestAttachments.findById(id)).thenReturn(Optional.of(ContestAttachment.builder()
            .contest(contest(contestId)).fileUrl("/uploads/notices/guide.pdf").fileName("guide.pdf")
            .contentType("application/pdf").fileSize((long) EXPECTED.length).build()));
    }

    private static Notice notice(Long id) {
        Notice notice = new Notice();
        notice.setId(id);
        return notice;
    }

    private static Contest contest(Long id) {
        Contest contest = new Contest();
        contest.setId(id);
        return contest;
    }

    private static Authentication withRole(UserRole role) {
        return new UsernamePasswordAuthenticationToken("someone", null,
            List.of(new SimpleGrantedAuthority(role.getAuthority())));
    }

    private static Authentication anonymous() {
        return new AnonymousAuthenticationToken("key", "anonymousUser",
            List.of(new SimpleGrantedAuthority("ROLE_ANONYMOUS")));
    }
}

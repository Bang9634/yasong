package com.bang9634.yasongmuseum.notice.repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.Limit;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import com.bang9634.yasongmuseum.notice.dto.NoticeNavigationItem;
import com.bang9634.yasongmuseum.notice.entity.Notice;

@Repository
public interface NoticeRepository extends JpaRepository<Notice, Long>{
    
    @Query("""
        SELECT n FROM Notice n
        WHERE n.id = :id
        AND n.deletedAt IS NULL
        AND n.status = 'PUBLISHED'
        """)
    Optional<Notice> findVisibleNoticeById(Long id);

        @Query("""
        SELECT n FROM Notice n
        WHERE n.id = :id
        AND n.deletedAt IS NULL
        """)
    Optional<Notice> findNoticeById(Long id);

    /**
     * Fetch all notices that are not deleted, regardless of their status.
     * @apiNote Used for admin purposes.
     */
    @Query("""
        SELECT n FROM Notice n
        WHERE n.deletedAt IS NULL
        ORDER BY n.isPinned DESC, n.createdAt DESC    
        """)
    List<Notice> findAllNotDeleted();

    /**
     * Find visible notices with pagination and filtering
     */
    @Query("""
        SELECT n FROM Notice n
        WHERE n.deletedAt IS NULL
        AND (:status IS NULL OR CAST(n.status AS string) = :status)
        AND (:search IS NULL OR 
             LOWER(n.title) LIKE LOWER(CONCAT('%', :search, '%')) OR
             LOWER(n.content) LIKE LOWER(CONCAT('%', :search, '%')))
        AND (:category IS NULL OR CAST(n.category AS string) = :category)
        ORDER BY n.isPinned DESC, n.createdAt DESC, n.id DESC
        """)
    Page<Notice> findFiltered(
        @Param("search") String search,
        @Param("category") String category,
        @Param("status") String status,
        Pageable pageable
    );

    /*
     * Previous/next lookups follow the list order used by findFiltered
     * (isPinned DESC, createdAt DESC, id DESC) over publicly visible notices.
     */

    /**
     * Visible notices listed above the given position, nearest first.
     */
    @Query("""
        SELECT new com.bang9634.yasongmuseum.notice.dto.NoticeNavigationItem(n.id, n.title)
        FROM Notice n
        WHERE n.deletedAt IS NULL
        AND n.status = 'PUBLISHED'
        AND (
            (n.isPinned = true AND n.isPinned <> :pinned)
            OR (n.isPinned = :pinned AND (
                n.createdAt > :createdAt
                OR (n.createdAt = :createdAt AND n.id > :id)))
        )
        ORDER BY n.isPinned ASC, n.createdAt ASC, n.id ASC
        """)
    List<NoticeNavigationItem> findVisibleListedBefore(
        @Param("pinned") boolean pinned,
        @Param("createdAt") LocalDateTime createdAt,
        @Param("id") Long id,
        Limit limit
    );

    /**
     * Visible notices listed below the given position, nearest first.
     */
    @Query("""
        SELECT new com.bang9634.yasongmuseum.notice.dto.NoticeNavigationItem(n.id, n.title)
        FROM Notice n
        WHERE n.deletedAt IS NULL
        AND n.status = 'PUBLISHED'
        AND (
            (n.isPinned = false AND n.isPinned <> :pinned)
            OR (n.isPinned = :pinned AND (
                n.createdAt < :createdAt
                OR (n.createdAt = :createdAt AND n.id < :id)))
        )
        ORDER BY n.isPinned DESC, n.createdAt DESC, n.id DESC
        """)
    List<NoticeNavigationItem> findVisibleListedAfter(
        @Param("pinned") boolean pinned,
        @Param("createdAt") LocalDateTime createdAt,
        @Param("id") Long id,
        Limit limit
    );
}

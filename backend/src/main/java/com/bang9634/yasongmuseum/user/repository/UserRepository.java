package com.bang9634.yasongmuseum.user.repository;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import com.bang9634.yasongmuseum.user.entity.User;
import com.bang9634.yasongmuseum.user.entity.UserRole;

import jakarta.persistence.LockModeType;

@Repository
public interface UserRepository extends JpaRepository<User, Long>{
    Optional<User> findByUsername(String username);

    boolean existsByUsername(String username);
    boolean existsByEmail(String email);
    boolean existsByRole(UserRole role);

    /**
     * Locks every account with the given role (SELECT ... FOR UPDATE) until the surrounding
     * transaction ends, so concurrent role changes and deletions are evaluated one at a time.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT u FROM User u WHERE u.role = :role ORDER BY u.id")
    List<User> findAllByRoleForUpdate(@Param("role") UserRole role);

    /**
     * Locking read of one account's current password hash, bypassing the persistence context so
     * the value reflects committed data; empty if the account no longer exists.
     */
    @Query(value = "SELECT password FROM users WHERE id = :id FOR UPDATE", nativeQuery = true)
    Optional<String> findPasswordHashByIdForUpdate(@Param("id") Long id);

    /**
     * Invalidates every access token issued to the user so far.
     * Pending entity changes are flushed first; the in-memory entity's version is not refreshed.
     */
    @Modifying(flushAutomatically = true)
    @Query("UPDATE User u SET u.tokenVersion = u.tokenVersion + 1 WHERE u.id = :id")
    int incrementTokenVersion(@Param("id") Long id);
}

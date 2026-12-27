package com.bang9634.yasongmuseum.user.service;

import java.util.List;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.bang9634.yasongmuseum.user.dto.ChangePasswordRequest;
import com.bang9634.yasongmuseum.user.dto.DeleteUserRequest;
import com.bang9634.yasongmuseum.user.dto.UpdateUserRequest;
import com.bang9634.yasongmuseum.user.dto.UserResponse;
import com.bang9634.yasongmuseum.user.entity.User;
import com.bang9634.yasongmuseum.user.entity.UserRole;
import com.bang9634.yasongmuseum.user.exception.DuplicateEmailException;
import com.bang9634.yasongmuseum.user.exception.InvalidPasswordException;
import com.bang9634.yasongmuseum.user.exception.LastAdministratorException;
import com.bang9634.yasongmuseum.user.exception.UserNotFoundException;
import com.bang9634.yasongmuseum.user.repository.UserRepository;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * User Service
 * Handles user-related business logic.
 */
@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class UserService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;

    public UserResponse getUserByUsername(String username) {
        log.info("Fetching user by username: {}", username);
        User user = userRepository.findByUsername(username)
            .orElseThrow(() -> {
                log.error("User not found with username: {}", username);
                return new UserNotFoundException("사용자를 찾을 수 없습니다.");
            });

        log.info("User found: {}", user.getUsername());
        return UserResponse.from(user);
    }

    @Transactional
    public UserResponse updateUserByUsername(String username, UpdateUserRequest request) {
        log.info("Updating user by username: {}", username);
        User user = userRepository.findByUsername(username)
            .orElseThrow(() -> new UserNotFoundException("사용자를 찾을 수 없습니다."));

        if (!user.getEmail().equals(request.getEmail()) &&
            userRepository.existsByEmail(request.getEmail())) {
            log.error("Email already in use: {}", request.getEmail());
            throw new DuplicateEmailException("이미 사용 중인 이메일입니다.");
        }

        user.setName(request.getName());
        user.setEmail(request.getEmail());

        User updatedUser = userRepository.save(user);
        log.info("User updated successfully: {}", updatedUser.getUsername());

        return UserResponse.from(updatedUser);
    }

    @Transactional
    public void deleteUserByUsername(String username, DeleteUserRequest request) {
        log.info("Deleting user by username: {}", username);

        User user = userRepository.findByUsername(username)
            .orElseThrow(() -> new UserNotFoundException("사용자를 찾을 수 없습니다."));

        // Verify the password before taking the administrator lock so failed attempts never hold it.
        String verifiedHash = user.getPassword();
        if (!passwordEncoder.matches(request.getPassword(), verifiedHash)) {
            log.error("Password does not match for user: {}", username);
            throw new InvalidPasswordException("비밀번호가 일치하지 않습니다.");
        }

        List<User> administrators = lockAdministrators();
        // Re-read under lock: the account may have been deleted, or its password changed, meanwhile.
        String currentHash = userRepository.findPasswordHashByIdForUpdate(user.getId())
            .orElseThrow(() -> new UserNotFoundException("사용자를 찾을 수 없습니다."));
        if (!currentHash.equals(verifiedHash)) {
            log.error("Password changed during account deletion for user: {}", username);
            throw new InvalidPasswordException("비밀번호가 일치하지 않습니다.");
        }
        ensureAnotherAdministratorRemains(administrators, user);
        userRepository.delete(user);
        Long targetId = user.getId();
        UserRole role = user.getRole();
        String actor = currentActor();
        afterCommit(() -> log.info("Audit: user deleted actor={} targetId={} role={} selfDeletion=true",
            actor, targetId, role));
    }

    @Transactional
    public void changePasswordByUsername(String username, ChangePasswordRequest request) {
        log.info("Changing password for user: {}", username);

        User user = userRepository.findByUsername(username)
            .orElseThrow(() -> new UserNotFoundException("사용자를 찾을 수 없습니다."));

        if (!passwordEncoder.matches(request.getCurrentPassword(), user.getPassword())) {
            log.error("Current password does not match for user: {}", username);
            throw new InvalidPasswordException("현재 비밀번호가 일치하지 않습니다.");
        }

        user.setPassword(passwordEncoder.encode(request.getNewPassword()));
        userRepository.save(user);
        userRepository.incrementTokenVersion(user.getId());

        log.info("Password changed successfully: {}", username);
    }

    public List<UserResponse> getAllUsers() {
        log.info("Fetching all users");
        List<User> users = userRepository.findAll();
        log.info("Total users found: {}", users.size());
        return users.stream()
                .map(UserResponse::from)
                .toList();
    }

    @Transactional
    public UserResponse updateUserRole(Long id, UserRole newRole) {
        log.info("Updating role for user ID: {}", id);
        List<User> administrators = lockAdministrators();

        User user = userRepository.findById(id)
            .orElseThrow(() -> new UserNotFoundException("사용자를 찾을 수 없습니다."));

        UserRole previousRole = user.getRole();
        if (newRole != UserRole.ADMIN) {
            ensureAnotherAdministratorRemains(administrators, user);
        }
        if (previousRole != newRole) {
            user.setRole(newRole);
            userRepository.save(user);
            userRepository.incrementTokenVersion(user.getId());
        }

        Long targetId = user.getId();
        String actor = currentActor();
        afterCommit(() -> log.info("Audit: user role changed actor={} targetId={} fromRole={} toRole={}",
            actor, targetId, previousRole, newRole));
        return UserResponse.from(user);
    }

    @Transactional
    public void deleteUserById(Long id) {
        log.info("Deleting user by ID: {}", id);
        List<User> administrators = lockAdministrators();

        User user = userRepository.findById(id)
            .orElseThrow(() -> new UserNotFoundException("사용자를 찾을 수 없습니다."));

        ensureAnotherAdministratorRemains(administrators, user);
        userRepository.delete(user);
        Long targetId = user.getId();
        UserRole role = user.getRole();
        String actor = currentActor();
        afterCommit(() -> log.info("Audit: user deleted actor={} targetId={} role={} selfDeletion=false",
            actor, targetId, role));
    }

    /**
     * Row-locks all ADMIN accounts for the rest of the transaction. Every role change and
     * deletion takes this lock before reading its target, so concurrent requests (for example
     * two administrators demoting each other) are evaluated one after another against
     * committed data instead of both seeing two administrators.
     */
    private List<User> lockAdministrators() {
        return userRepository.findAllByRoleForUpdate(UserRole.ADMIN);
    }

    /**
     * Rejects removing ADMIN from {@code target} when it is the only administrator.
     * Membership is taken from the locked query result rather than the entity's role field,
     * so a target loaded earlier in the persistence context cannot hide a fresh ADMIN role.
     */
    private void ensureAnotherAdministratorRemains(List<User> administrators, User target) {
        boolean targetIsAdministrator = administrators.stream()
            .anyMatch(admin -> admin.getId().equals(target.getId()));
        if (targetIsAdministrator && administrators.size() <= 1) {
            log.warn("Rejected removal of the last administrator: actor={} targetId={}",
                currentActor(), target.getId());
            throw new LastAdministratorException("최소 한 명의 최고 관리자 계정이 유지되어야 합니다.");
        }
    }

    /** Runs {@code action} only once the current transaction commits, or immediately without one. */
    static void afterCommit(Runnable action) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            action.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                action.run();
            }
        });
    }

    private static String currentActor() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        return authentication == null ? "anonymous" : authentication.getName();
    }
}
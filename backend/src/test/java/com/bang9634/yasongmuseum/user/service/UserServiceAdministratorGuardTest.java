package com.bang9634.yasongmuseum.user.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.bang9634.yasongmuseum.user.dto.DeleteUserRequest;
import com.bang9634.yasongmuseum.user.entity.User;
import com.bang9634.yasongmuseum.user.entity.UserRole;
import com.bang9634.yasongmuseum.user.exception.InvalidPasswordException;
import com.bang9634.yasongmuseum.user.exception.LastAdministratorException;
import com.bang9634.yasongmuseum.user.exception.UserNotFoundException;
import com.bang9634.yasongmuseum.user.repository.UserRepository;

class UserServiceAdministratorGuardTest {
    private UserRepository repository;
    private PasswordEncoder encoder;
    private UserService service;

    @BeforeEach
    void setUp() {
        repository = mock(UserRepository.class);
        encoder = mock(PasswordEncoder.class);
        service = new UserService(repository, encoder);
    }

    @Test
    void demotingTheOnlyAdministratorIsRejectedWithConflict() {
        User admin = user(1L, "admin-one", UserRole.ADMIN);
        when(repository.findAllByRoleForUpdate(UserRole.ADMIN)).thenReturn(List.of(admin));
        when(repository.findById(1L)).thenReturn(Optional.of(admin));

        var error = assertThrows(LastAdministratorException.class,
            () -> service.updateUserRole(1L, UserRole.MANAGER));

        assertEquals(HttpStatus.CONFLICT, error.getStatus());
        assertEquals(UserRole.ADMIN, admin.getRole());
        verify(repository, never()).save(any());
    }

    @Test
    void demotionIsAllowedWhileAnotherAdministratorRemains() {
        User first = user(1L, "admin-one", UserRole.ADMIN);
        User second = user(2L, "admin-two", UserRole.ADMIN);
        when(repository.findAllByRoleForUpdate(UserRole.ADMIN)).thenReturn(List.of(first, second));
        when(repository.findById(1L)).thenReturn(Optional.of(first));

        assertEquals(UserRole.USER, service.updateUserRole(1L, UserRole.USER).getRole());
        verify(repository).save(first);
    }

    @Test
    void keepingTheOnlyAdministratorAsAdministratorIsAllowed() {
        User admin = user(1L, "admin-one", UserRole.ADMIN);
        when(repository.findAllByRoleForUpdate(UserRole.ADMIN)).thenReturn(List.of(admin));
        when(repository.findById(1L)).thenReturn(Optional.of(admin));

        assertEquals(UserRole.ADMIN, service.updateUserRole(1L, UserRole.ADMIN).getRole());
    }

    @Test
    void changingANonAdministratorRoleIsUnaffectedByTheAdministratorCount() {
        User admin = user(1L, "admin-one", UserRole.ADMIN);
        User member = user(2L, "member", UserRole.USER);
        when(repository.findAllByRoleForUpdate(UserRole.ADMIN)).thenReturn(List.of(admin));
        when(repository.findById(2L)).thenReturn(Optional.of(member));

        assertEquals(UserRole.MANAGER, service.updateUserRole(2L, UserRole.MANAGER).getRole());
    }

    @Test
    void administratorsAreLockedBeforeTheTargetIsRead() {
        User first = user(1L, "admin-one", UserRole.ADMIN);
        User second = user(2L, "admin-two", UserRole.ADMIN);
        when(repository.findAllByRoleForUpdate(UserRole.ADMIN)).thenReturn(List.of(first, second));
        when(repository.findById(1L)).thenReturn(Optional.of(first));

        service.deleteUserById(1L);

        InOrder order = inOrder(repository);
        order.verify(repository).findAllByRoleForUpdate(UserRole.ADMIN);
        order.verify(repository).findById(1L);
        order.verify(repository).delete(first);
    }

    @Test
    void lockedMembershipDecidesEvenIfTheLoadedEntityLooksStale() {
        User stale = user(1L, "admin-one", UserRole.USER);
        when(repository.findAllByRoleForUpdate(UserRole.ADMIN)).thenReturn(List.of(user(1L, "admin-one", UserRole.ADMIN)));
        when(repository.findById(1L)).thenReturn(Optional.of(stale));

        assertThrows(LastAdministratorException.class, () -> service.deleteUserById(1L));
        verify(repository, never()).delete(any());
    }

    @Test
    void deletingTheOnlyAdministratorByIdIsRejected() {
        User admin = user(1L, "admin-one", UserRole.ADMIN);
        when(repository.findAllByRoleForUpdate(UserRole.ADMIN)).thenReturn(List.of(admin));
        when(repository.findById(1L)).thenReturn(Optional.of(admin));

        assertThrows(LastAdministratorException.class, () -> service.deleteUserById(1L));
        verify(repository, never()).delete(any());
    }

    @Test
    void theOnlyAdministratorCannotDeleteTheirOwnAccount() {
        User admin = user(1L, "admin-one", UserRole.ADMIN);
        when(repository.findAllByRoleForUpdate(UserRole.ADMIN)).thenReturn(List.of(admin));
        when(repository.findByUsername("admin-one")).thenReturn(Optional.of(admin));
        when(repository.findPasswordHashByIdForUpdate(1L)).thenReturn(Optional.of("hash"));
        when(encoder.matches("correct-password", "hash")).thenReturn(true);

        assertThrows(LastAdministratorException.class,
            () -> service.deleteUserByUsername("admin-one", deleteRequest("correct-password")));
        verify(repository, never()).delete(any());
    }

    @Test
    void ordinaryUsersCanStillDeleteTheirOwnAccount() {
        User admin = user(1L, "admin-one", UserRole.ADMIN);
        User member = user(2L, "member", UserRole.USER);
        when(repository.findAllByRoleForUpdate(UserRole.ADMIN)).thenReturn(List.of(admin));
        when(repository.findByUsername("member")).thenReturn(Optional.of(member));
        when(repository.findPasswordHashByIdForUpdate(2L)).thenReturn(Optional.of("hash"));
        when(encoder.matches("correct-password", "hash")).thenReturn(true);

        service.deleteUserByUsername("member", deleteRequest("correct-password"));
        verify(repository).delete(member);
    }

    @Test
    void aWrongPasswordIsRejectedWithoutTakingTheAdministratorLock() {
        User admin = user(1L, "admin-one", UserRole.ADMIN);
        when(repository.findByUsername("admin-one")).thenReturn(Optional.of(admin));
        when(encoder.matches("wrong-password", "hash")).thenReturn(false);

        assertThrows(InvalidPasswordException.class,
            () -> service.deleteUserByUsername("admin-one", deleteRequest("wrong-password")));
        verify(repository, never()).findAllByRoleForUpdate(any());
        verify(repository, never()).delete(any());
    }

    @Test
    void selfDeletionChecksThePasswordBeforeLockingAndRereadsTheAccountUnderTheLock() {
        User admin = user(1L, "admin-one", UserRole.ADMIN);
        User member = user(2L, "member", UserRole.USER);
        when(repository.findByUsername("member")).thenReturn(Optional.of(member));
        when(encoder.matches("correct-password", "hash")).thenReturn(true);
        when(repository.findAllByRoleForUpdate(UserRole.ADMIN)).thenReturn(List.of(admin));
        when(repository.findPasswordHashByIdForUpdate(2L)).thenReturn(Optional.of("hash"));

        service.deleteUserByUsername("member", deleteRequest("correct-password"));

        InOrder order = inOrder(repository, encoder);
        order.verify(repository).findByUsername("member");
        order.verify(encoder).matches("correct-password", "hash");
        order.verify(repository).findAllByRoleForUpdate(UserRole.ADMIN);
        order.verify(repository).findPasswordHashByIdForUpdate(2L);
        order.verify(repository).delete(member);
    }

    @Test
    void selfDeletionOfAnAccountRemovedConcurrentlyReportsNotFound() {
        User admin = user(1L, "admin-one", UserRole.ADMIN);
        User member = user(2L, "member", UserRole.USER);
        when(repository.findByUsername("member")).thenReturn(Optional.of(member));
        when(encoder.matches("correct-password", "hash")).thenReturn(true);
        when(repository.findAllByRoleForUpdate(UserRole.ADMIN)).thenReturn(List.of(admin));
        when(repository.findPasswordHashByIdForUpdate(2L)).thenReturn(Optional.empty());

        assertThrows(UserNotFoundException.class,
            () -> service.deleteUserByUsername("member", deleteRequest("correct-password")));
        verify(repository, never()).delete(any());
    }

    @Test
    void selfDeletionIsRejectedWhenThePasswordChangedAfterVerification() {
        User admin = user(1L, "admin-one", UserRole.ADMIN);
        User member = user(2L, "member", UserRole.USER);
        when(repository.findByUsername("member")).thenReturn(Optional.of(member));
        when(encoder.matches("correct-password", "hash")).thenReturn(true);
        when(repository.findAllByRoleForUpdate(UserRole.ADMIN)).thenReturn(List.of(admin));
        when(repository.findPasswordHashByIdForUpdate(2L)).thenReturn(Optional.of("changed-hash"));

        assertThrows(InvalidPasswordException.class,
            () -> service.deleteUserByUsername("member", deleteRequest("correct-password")));
        verify(repository, never()).delete(any());
        verify(encoder, times(1)).matches(any(), any());
    }

    @Test
    void auditActionsRunOnlyAfterCommit() {
        List<String> recorded = new ArrayList<>();
        TransactionSynchronizationManager.initSynchronization();
        try {
            UserService.afterCommit(() -> recorded.add("committed"));
            assertTrue(recorded.isEmpty());
            for (TransactionSynchronization sync : TransactionSynchronizationManager.getSynchronizations()) {
                sync.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK);
            }
            assertTrue(recorded.isEmpty(), "Nothing is recorded when the transaction rolls back.");
            TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
            assertEquals(List.of("committed"), recorded);
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void auditActionsRunImmediatelyWithoutATransaction() {
        List<String> recorded = new ArrayList<>();
        UserService.afterCommit(() -> recorded.add("immediate"));
        assertEquals(List.of("immediate"), recorded);
    }

    @Test
    void roleChangeDefersItsAuditRecordUntilCommit() {
        User first = user(1L, "admin-one", UserRole.ADMIN);
        User second = user(2L, "admin-two", UserRole.ADMIN);
        when(repository.findAllByRoleForUpdate(UserRole.ADMIN)).thenReturn(List.of(first, second));
        when(repository.findById(1L)).thenReturn(Optional.of(first));
        TransactionSynchronizationManager.initSynchronization();
        try {
            service.updateUserRole(1L, UserRole.USER);
            assertEquals(1, TransactionSynchronizationManager.getSynchronizations().size());
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    private static DeleteUserRequest deleteRequest(String password) {
        DeleteUserRequest request = new DeleteUserRequest();
        request.setPassword(password);
        return request;
    }

    private static User user(Long id, String username, UserRole role) {
        User user = new User();
        user.setId(id);
        user.setUsername(username);
        user.setEmail(username + "@example.test");
        user.setName(username);
        user.setPassword("hash");
        user.setRole(role);
        return user;
    }
}

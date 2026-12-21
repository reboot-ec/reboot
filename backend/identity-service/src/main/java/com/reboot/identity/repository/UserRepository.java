package com.reboot.identity.repository;

import com.reboot.identity.model.User;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

@Repository
public interface UserRepository extends JpaRepository<User, UUID> {

    @Query(value = """
            SELECT u.* FROM users u
            JOIN oidc_user_links link ON link.user_id = u.id
            WHERE link.issuer = :issuer AND link.subject = :subject
            """, nativeQuery = true)
    Optional<User> findByOidcIdentity(@Param("issuer") String issuer, @Param("subject") String subject);

    @org.springframework.data.jpa.repository.Modifying(clearAutomatically = true)
    @Query("""
            update User u set u.accountCategory = :category, u.classificationStatus = 'VERIFIED',
                u.firstSelectionEligible = false
            where u.id = :id and u.firstSelectionEligible = true and u.classificationStatus = 'PENDING'
                and u.accountCategory is null and u.authProvider = com.reboot.identity.model.AuthProvider.OIDC
                and u.status = com.reboot.identity.model.UserStatus.ACTIVE
            """)
    int selectOnce(@Param("id") UUID id, @Param("category") String category);

    Optional<User> findByEmail(String email);

    Optional<User> findByUsername(String username);

    boolean existsByEmail(String email);

    boolean existsByUsername(String username);
}

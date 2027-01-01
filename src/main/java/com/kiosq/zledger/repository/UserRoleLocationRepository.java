package com.kiosq.zledger.repository;

import com.kiosq.zledger.domain.entities.UserRoleLocation;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * Repository untuk {@link UserRoleLocation}.
 */
public interface UserRoleLocationRepository extends JpaRepository<UserRoleLocation, UserRoleLocation.Key> {

    List<UserRoleLocation> findByUserIdIn(Collection<UUID> userIds);

    @Query("select l from UserRoleLocation l where l.userId = (select u.id from AppUser u where u.username = :username)")
    List<UserRoleLocation> findByUsername(@Param("username") String username);

    @Modifying(clearAutomatically = false, flushAutomatically = true)
    @Query("delete from UserRoleLocation l where l.userId = :userId")
    void deleteByUserId(@Param("userId") UUID userId);
}

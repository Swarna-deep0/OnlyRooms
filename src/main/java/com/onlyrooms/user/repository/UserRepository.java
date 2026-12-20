package com.onlyrooms.user.repository;

import com.onlyrooms.user.entity.User;
import com.onlyrooms.user.entity.UserRole;
import org.springframework.data.mongodb.repository.MongoRepository;

import java.util.Optional;

public interface UserRepository extends MongoRepository<User, String> {

    Optional<User> findByEmail(String email);

    Optional<User> findByPhone(String phone);

    Optional<User> findByEmailAndRole(String email, UserRole role);

    Optional<User> findByPhoneAndRole(String phone, UserRole role);

    Optional<User> findByGoogleSubject(String googleSubject);

    boolean existsByEmail(String email);

    boolean existsByPhone(String phone);

    boolean existsByRole(UserRole role);
}
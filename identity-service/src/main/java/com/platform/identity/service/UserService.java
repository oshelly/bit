package com.platform.identity.service;

import com.platform.identity.domain.PhoneNumber;
import com.platform.identity.domain.User;
import com.platform.identity.domain.exception.ResourceNotFoundException;
import com.platform.identity.domain.exception.UnauthorizedException;
import com.platform.identity.domain.port.UserStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
public class UserService {

    private static final Logger LOGGER = LoggerFactory.getLogger(UserService.class);

    private final UserStore users;

    public UserService(UserStore users) {
        this.users = users;
    }

    /** A valid token whose user no longer exists is an authentication failure, not a 404. */
    public User me(UUID userId) {
        User user = users.findById(userId).orElseThrow(UnauthorizedException::new);
        LOGGER.debug("Profile lookup: user={}", userId);
        return user;
    }

    public User searchByPhone(String rawPhone) {
        PhoneNumber phone = PhoneNumber.of(rawPhone, "phone");
        User user = users.findByPhone(phone).orElseThrow(() -> ResourceNotFoundException.userByPhone(phone));
        LOGGER.debug("User search hit for {}: user={}", phone.masked(), user.userId());
        return user;
    }
}

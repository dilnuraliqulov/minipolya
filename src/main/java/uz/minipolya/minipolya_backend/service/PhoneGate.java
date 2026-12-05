package uz.minipolya.minipolya_backend.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import uz.minipolya.minipolya_backend.entity.User;
import uz.minipolya.minipolya_backend.exception.PhoneRequiredException;
import uz.minipolya.minipolya_backend.exception.ResourceNotFoundException;
import uz.minipolya.minipolya_backend.repository.UserRepository;

import java.util.UUID;

/**
 * The one check for "this action needs a verified phone": creating a booking or a recurring
 * series, creating or joining a game, and owner registration (an application, or the first
 * stadium). Called first in each of those, before any row is written or ATMOS is called.
 * Browsing, stadium pages and adding a card never call it.
 */
@Component
@RequiredArgsConstructor
public class PhoneGate {

    private final UserRepository userRepository;

    /** @throws PhoneRequiredException 409 PHONE_REQUIRED when the user has no verified phone */
    public void require(UUID userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));
        if (!user.hasVerifiedPhone()) {
            throw new PhoneRequiredException();
        }
    }
}

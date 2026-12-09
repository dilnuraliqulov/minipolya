package uz.minipolya.minipolya_backend.mapper;

import org.mapstruct.BeanMapping;
import org.mapstruct.Builder;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingTarget;
import org.mapstruct.NullValuePropertyMappingStrategy;
import uz.minipolya.minipolya_backend.dto.request.UpdateUserRequest;
import uz.minipolya.minipolya_backend.dto.response.UserResponse;
import uz.minipolya.minipolya_backend.entity.User;
import uz.minipolya.minipolya_backend.util.PhoneMask;

/**
 * Entity ↔ DTO mapping for users. Builder is disabled so MapStruct uses
 * setters, which keeps the boolean {@code isOwner}/{@code isAdmin} property
 * names aligned on both sides (Lombok's {@code isX} getter/setter convention).
 */
@Mapper(componentModel = "spring", builder = @Builder(disableBuilder = true), imports = PhoneMask.class)
public interface UserMapper {

    @Mapping(target = "phoneVerified", expression = "java(user.hasVerifiedPhone())")
    @Mapping(target = "maskedPhone", expression = "java(user.getPhone() == null ? null : PhoneMask.mask(user.getPhone()))")
    UserResponse toResponse(User user);

    /** Applies only the non-null fields from the request onto the existing user. */
    // firstName, lastName, phone and avatar are validated and applied by UserService.
    @BeanMapping(nullValuePropertyMappingStrategy = NullValuePropertyMappingStrategy.IGNORE)
    @Mapping(target = "firstName", ignore = true)
    @Mapping(target = "lastName", ignore = true)
    @Mapping(target = "phone", ignore = true)
    @Mapping(target = "phoneVerifiedAt", ignore = true)
    @Mapping(target = "languageChosenAt", ignore = true)
    @Mapping(target = "avatar", ignore = true)
    void updateUserFromRequest(UpdateUserRequest request, @MappingTarget User user);
}

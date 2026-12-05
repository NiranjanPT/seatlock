package com.seatlock.auth.api;

import com.seatlock.auth.api.dto.UserResponse;
import com.seatlock.auth.domain.User;
import org.mapstruct.InjectionStrategy;
import org.mapstruct.Mapper;
import org.mapstruct.MappingConstants;

/**
 * Entity to DTO mapping, generated at compile time by MapStruct (plain getter calls, no reflection). The entity never
 * leaves the service, so the password hash cannot leak into a response by accident.
 */
@Mapper(componentModel = MappingConstants.ComponentModel.SPRING, injectionStrategy = InjectionStrategy.CONSTRUCTOR)
public interface UserMapper {

    UserResponse toResponse(User user);
}

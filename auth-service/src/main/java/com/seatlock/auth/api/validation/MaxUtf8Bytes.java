package com.seatlock.auth.api.validation;

import jakarta.validation.Constraint;
import jakarta.validation.Payload;
import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * The string's UTF-8 encoding must be at most {@link #value()} bytes.
 *
 * <p>Why not {@code @Size}: {@code @Size} counts characters, but BCrypt's limit is 72 <em>bytes</em>, and characters
 * such as "é" or emoji take 2-4 bytes. Without this check a long non-ASCII password would make BCrypt throw
 * (HTTP 500) instead of returning a clean 400.
 */
@Documented
@Constraint(validatedBy = MaxUtf8BytesValidator.class)
@Target({ElementType.FIELD, ElementType.PARAMETER, ElementType.RECORD_COMPONENT})
@Retention(RetentionPolicy.RUNTIME)
public @interface MaxUtf8Bytes {

    int value();

    String message() default "must be at most {value} bytes";

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};
}

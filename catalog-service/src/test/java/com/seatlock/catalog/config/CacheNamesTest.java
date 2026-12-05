package com.seatlock.catalog.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

/** CLAUDE.md decision 9: every Redis cache name carries a schema version, so a changed DTO never reads old entries. */
class CacheNamesTest {

    @Test
    void everyCacheNameEndsWithAVersion() throws IllegalAccessException {
        List<Field> constants = Arrays.stream(CacheNames.class.getDeclaredFields())
                .filter(field -> Modifier.isStatic(field.getModifiers()) && field.getType() == String.class)
                .toList();

        assertThat(constants).hasSize(6);
        for (Field field : constants) {
            assertThat((String) field.get(null)).as(field.getName()).matches("[a-z-]+:v\\d+");
        }
    }
}

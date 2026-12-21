package com.example.EasyApply.Config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.convert.converter.Converter;
import org.springframework.core.convert.support.GenericConversionService;
import org.springframework.core.serializer.support.DeserializingConverter;
import org.springframework.core.serializer.support.SerializingConverter;

/**
 * Sessions are stored in Postgres (Spring Session JDBC). Stored attributes are Java-serialized; after a
 * library upgrade an old session may no longer deserialize. Instead of failing every request of that browser
 * with a 500, such attributes are dropped and the user simply signs in again.
 */
@Configuration
public class SessionConfig {

    private static final Logger log = LoggerFactory.getLogger(SessionConfig.class);

    @Bean("springSessionConversionService")
    public GenericConversionService springSessionConversionService() {
        GenericConversionService conversionService = new GenericConversionService();
        conversionService.addConverter(Object.class, byte[].class, new SerializingConverter());
        DeserializingConverter deserializer = new DeserializingConverter(SessionConfig.class.getClassLoader());
        conversionService.addConverter(byte[].class, Object.class, (Converter<byte[], Object>) source -> {
            try {
                return deserializer.convert(source);
            } catch (RuntimeException e) {
                log.info("Dropping an unreadable session attribute (the user will sign in again): {}", e.getMessage());
                return null;
            }
        });
        return conversionService;
    }
}

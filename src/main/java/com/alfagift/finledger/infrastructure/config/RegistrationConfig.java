package com.alfagift.finledger.infrastructure.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** Mendaftarkan konfigurasi registrasi publik. */
@Configuration
@EnableConfigurationProperties(RegistrationProperties.class)
public class RegistrationConfig {
}

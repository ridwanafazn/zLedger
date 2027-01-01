package com.kiosq.zledger.remote;

import lombok.EqualsAndHashCode;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.context.TypeExcludeFilter;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.type.classreading.MetadataReader;
import org.springframework.core.type.classreading.MetadataReaderFactory;

/**
 * Melewati modul yang dijalankan service lain saat Spring memindai class.
 */
@RequiredArgsConstructor
@EqualsAndHashCode(callSuper = false)
class ModuleFilter extends TypeExcludeFilter {

    private final ServiceRole role;

    @Override
    public boolean match(MetadataReader reader, MetadataReaderFactory factory) {
        return !role.runs(reader.getClassMetadata().getClassName());
    }

    /** Didaftarkan di META-INF/spring.factories, karena harus ada sebelum pemindaian dimulai. */
    static class Initializer implements ApplicationContextInitializer<ConfigurableApplicationContext> {

        @Override
        public void initialize(ConfigurableApplicationContext context) {
            ServiceRole.active(context.getEnvironment()).ifPresent(role ->
                    context.getBeanFactory().registerSingleton("moduleFilter", new ModuleFilter(role)));
        }
    }
}

package com.aisep.access.infrastructure;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Registers the access interceptor for every request mapping. */
@Configuration(proxyBeanMethods = false)
class AccessWebConfig implements WebMvcConfigurer {

    private final AccessEnforcementInterceptor interceptor;

    AccessWebConfig(AccessEnforcementInterceptor interceptor) {
        this.interceptor = interceptor;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(interceptor);
    }
}

package com.aisep.platform.infrastructure.transaction;

import java.util.concurrent.ThreadLocalRandom;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.aop.ProxyMethodInvocation;
import org.springframework.aop.support.ComposablePointcut;
import org.springframework.aop.support.DefaultPointcutAdvisor;
import org.springframework.aop.support.annotation.AnnotationMatchingPointcut;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Role;
import org.springframework.core.Ordered;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Retries a whole transaction that PostgreSQL chose as a deadlock victim (or could not lock in time).
 * PostgreSQL resolves a deadlock by aborting one of the transactions and expects the application to run
 * it again; under load (Phase 6 capacity run, D-239) the audit chain's lock, taken when a transaction
 * records its audit event, met row locks held by others. The advice sits outside the transaction
 * interceptor and acts only at the outermost transactional call, so the retry repeats a transaction that
 * was rolled back completely. Up to three attempts, with a short random pause between them.
 */
@Configuration(proxyBeanMethods = false)
public class DeadlockRetry {

    private static final Logger log = LoggerFactory.getLogger(DeadlockRetry.class);
    static final int ATTEMPTS = 3;

    @Bean
    @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
    static DefaultPointcutAdvisor deadlockRetryAdvisor() {
        ComposablePointcut pointcut = new ComposablePointcut(new AnnotationMatchingPointcut(Transactional.class, true))
                .union(AnnotationMatchingPointcut.forMethodAnnotation(Transactional.class))
                .intersection((Class<?> c) -> c.getName().startsWith("com.aisep."));
        DefaultPointcutAdvisor advisor = new DefaultPointcutAdvisor(pointcut, new Interceptor());
        advisor.setOrder(Ordered.HIGHEST_PRECEDENCE + 100);
        return advisor;
    }

    static final class Interceptor implements MethodInterceptor {
        @Override
        public Object invoke(MethodInvocation invocation) throws Throwable {
            if (TransactionSynchronizationManager.isActualTransactionActive() || !(invocation instanceof ProxyMethodInvocation pmi)) {
                return invocation.proceed();
            }
            for (int attempt = 1; ; attempt++) {
                try {
                    return pmi.invocableClone().proceed();
                } catch (PessimisticLockingFailureException e) {
                    if (attempt >= ATTEMPTS) {
                        throw e;
                    }
                    log.warn("Transaction {}.{} was a deadlock victim; running it again (attempt {} of {})",
                            invocation.getMethod().getDeclaringClass().getSimpleName(), invocation.getMethod().getName(), attempt + 1, ATTEMPTS);
                    Thread.sleep(ThreadLocalRandom.current().nextLong(10, 60) * attempt);
                }
            }
        }
    }
}

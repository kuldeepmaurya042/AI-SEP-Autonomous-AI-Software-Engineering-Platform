package com.aisep;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.lang.annotation.Annotation;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Input validation (SEC-16): every JSON request body is validated with Bean Validation ({@code @Valid}),
 * and every text, list and map in it has a length or format limit, also inside nested records. The
 * build fails when an endpoint accepts unbounded input.
 */
class RequestValidationRulesTest {

    private static final Set<Class<? extends Annotation>> TEXT_LIMITS = Set.of(Size.class, Pattern.class, Email.class);

    @Test
    @Tag("SEC-16")
    void everyRequestBodyIsValidatedAndBounded() throws Exception {
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(RestController.class));
        List<String> violations = new ArrayList<>();
        int bodies = 0;
        for (BeanDefinition bd : scanner.findCandidateComponents("com.aisep")) {
            Class<?> controller = Class.forName(bd.getBeanClassName());
            for (Method m : controller.getDeclaredMethods()) {
                for (Parameter p : m.getParameters()) {
                    if (!p.isAnnotationPresent(RequestBody.class)) {
                        continue;
                    }
                    bodies++;
                    String where = controller.getSimpleName() + "." + m.getName();
                    if (!p.isAnnotationPresent(Valid.class)) {
                        violations.add(where + ": @RequestBody without @Valid");
                    }
                    check(where, p.getType(), violations, new HashSet<>());
                }
            }
        }
        assertThat(bodies).as("request bodies found").isGreaterThan(50);
        assertThat(violations).isEmpty();
    }

    private static void check(String where, Class<?> type, List<String> violations, Set<Class<?>> seen) {
        if (!type.isRecord() || !seen.add(type)) {
            return;
        }
        for (RecordComponent c : type.getRecordComponents()) {
            String name = where + " " + type.getSimpleName() + "." + c.getName();
            Class<?> t = c.getType();
            AnnotatedElement field = field(type, c);
            if (t == String.class && !hasAny(c, field, TEXT_LIMITS)) {
                violations.add(name + ": text without @Size, @Pattern or @Email");
            }
            if ((Collection.class.isAssignableFrom(t) || Map.class.isAssignableFrom(t)) && !hasAny(c, field, Set.of(Size.class))) {
                violations.add(name + ": collection without @Size");
            }
            if (t.isRecord()) {
                if (!hasAny(c, field, Set.of(Valid.class))) {
                    violations.add(name + ": nested record without @Valid");
                }
                check(where, t, violations, seen);
            }
            if (Collection.class.isAssignableFrom(t) && c.getGenericType() instanceof ParameterizedType pt) {
                Type arg = pt.getActualTypeArguments()[0];
                if (arg instanceof Class<?> element && element.isRecord()) {
                    boolean cascades = hasAny(c, field, Set.of(Valid.class))
                            || c.getAnnotatedType() instanceof java.lang.reflect.AnnotatedParameterizedType apt
                            && apt.getAnnotatedActualTypeArguments()[0].isAnnotationPresent(Valid.class);
                    if (!cascades) {
                        violations.add(name + ": list of records without @Valid");
                    }
                    check(where, element, violations, seen);
                }
            }
        }
    }

    private static AnnotatedElement field(Class<?> type, RecordComponent c) {
        try {
            return type.getDeclaredField(c.getName());
        } catch (NoSuchFieldException e) {
            return c;
        }
    }

    private static boolean hasAny(RecordComponent c, AnnotatedElement field, Set<Class<? extends Annotation>> wanted) {
        for (Class<? extends Annotation> a : wanted) {
            if (c.isAnnotationPresent(a) || field.isAnnotationPresent(a) || c.getAnnotatedType().isAnnotationPresent(a)
                    || c.getAccessor().isAnnotationPresent(a)) {
                return true;
            }
        }
        return false;
    }
}

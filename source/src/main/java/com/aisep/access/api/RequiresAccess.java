package com.aisep.access.api;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Declares the operation a web endpoint performs (SEC-01). Every handler method must carry it;
 * the build fails otherwise, and an undeclared endpoint is refused at run time as well.
 *
 * <p>For project operations, the project is resolved on the server (SEC-02): either directly from
 * the path variable named by {@link #projectIdParam()}, or from a resource ID through the
 * {@code ProjectResolver} registered for {@link #resourceType()}.
 */
@Target({ElementType.METHOD, ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface RequiresAccess {

    Operation value();

    /** Path variable that holds the project ID. */
    String projectIdParam() default "";

    /** Resource type whose {@code ProjectResolver} maps {@link #resourceIdParam()} to its project. */
    String resourceType() default "";

    /** Path variable that holds the resource ID. */
    String resourceIdParam() default "";
}

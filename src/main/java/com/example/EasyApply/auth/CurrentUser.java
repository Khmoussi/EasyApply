package com.example.EasyApply.auth;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Injects the signed-in {@link com.example.EasyApply.domain.AppUser} into a controller method.
 * Answers 401 (JSON) when the request is not authenticated, and 403 {@code ACCOUNT_SUSPENDED} when an admin
 * suspended the account.
 */
@Target(ElementType.PARAMETER)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface CurrentUser {

    /** True where a suspended user must still get in: seeing their plan, paying bills, exporting or deleting their data. */
    boolean allowSuspended() default false;
}

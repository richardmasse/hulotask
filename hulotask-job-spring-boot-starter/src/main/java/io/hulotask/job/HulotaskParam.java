package io.hulotask.job;

import java.lang.annotation.*;

/** Names and documents a job parameter. Optional when the code is compiled with {@code -parameters}. */
@Target(ElementType.PARAMETER)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface HulotaskParam {
    /** Parameter name in the task's {@code params}. Defaults to the Java parameter name. */
    String value() default "";
    String description() default "";
    /** Required unless false, a default value is given, or the parameter is an {@code Optional}. */
    boolean required() default true;
    /** Value used when the task does not supply the parameter. */
    String defaultValue() default "";
}

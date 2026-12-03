package dae.pc.voters.security;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a CrudService method, other than its CRUD operations, as an operation on one of its records, which
 * AccessControlAspect checks the user can perform. The record is identified by the method's first argument, its id,
 * or, for reads, by the record the method returns.
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface AccessChecked {

    /**
     * The resource whose permissions apply, e.g. deaths for recording a citizen's death, the service's by default.
     */
    String resource() default "";

    Operation operation();

    /**
     * The record is the one the method returns, rather than its first argument's.
     */
    boolean byResult() default false;
}

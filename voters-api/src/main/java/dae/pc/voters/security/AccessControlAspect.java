package dae.pc.voters.security;

import dae.pc.voters.metrics.VotersMetrics;
import dae.pc.voters.service.CrudService;
import dae.pc.voters.service.NotFoundException;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Applies the signed in user's access, see AccessControl, to the services' operations:
 * <ul>
 *   <li>list - only returns the records the user can read, by supplying CrudService.list's access restriction</li>
 *   <li>get - 404 Not Found if the user can't read the record</li>
 *   <li>create - 403 Forbidden if the new record isn't one the user can create</li>
 *   <li>update - 404 Not Found if the user can't read the record, 403 Forbidden if they can't change it, or if the
 *   changed record isn't one they can change, e.g. moving a voter to a constituency they don't manage</li>
 *   <li>delete - 404 Not Found if the user can't read the record, 403 Forbidden if they can't delete it</li>
 *   <li>methods annotated with AccessChecked, e.g. recording a death, as update, or as get for reads</li>
 * </ul>
 * Changes are checked in the service's transaction, after they're made, and rolled back if they're not allowed.
 * Refusals, 403 Forbidden, and the changes made are counted in VotersMetrics.
 */
@Aspect
@Component
public class AccessControlAspect {

    private final AccessControl accessControl;
    private final TransactionTemplate transaction;
    private final VotersMetrics metrics;

    public AccessControlAspect(AccessControl accessControl, PlatformTransactionManager transactionManager,
                               VotersMetrics metrics) {
        this.accessControl = accessControl;
        this.metrics = metrics;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    @Around("execution(public * dae.pc.voters.service.CrudService+.list(..)) && target(service)")
    public Object list(ProceedingJoinPoint call, CrudService<?, ?, ?> service) throws Throwable {
        VoterPrincipal user = AccessControl.requireUser();
        Object[] args = call.getArgs();
        args[2] = counted(service.getResource(), Operation.READ, () -> readRestriction(user, service, service.getResource()));
        return call.proceed(args);
    }

    @Around("execution(public * dae.pc.voters.service.CrudService+.get(..)) && target(service) && args(id)")
    public Object get(ProceedingJoinPoint call, CrudService<?, ?, ?> service, Object id) throws Throwable {
        return counted(service.getResource(), Operation.READ, () -> {
            check(AccessControl.requireUser(), service, service.getResource(), id, Operation.READ);
            return call.proceed();
        });
    }

    @Around("execution(public * dae.pc.voters.service.CrudService+.create(..)) && target(service)")
    public Object create(ProceedingJoinPoint call, CrudService<?, ?, ?> service) throws Throwable {
        String resource = service.getResource();
        Object created = counted(resource, Operation.CREATE, () -> {
            VoterPrincipal user = AccessControl.requireUser();
            require(user, service, resource, Operation.CREATE);
            return inTransaction(() -> {
                Object result = call.proceed();
                checkResult(user, service, resource, idOf(service, result), Operation.CREATE);
                return result;
            });
        });
        metrics.recordChanged(resource, Operation.CREATE);
        return created;
    }

    @Around("execution(public * dae.pc.voters.service.CrudService+.update(..)) && target(service) && args(id, ..)")
    public Object update(ProceedingJoinPoint call, CrudService<?, ?, ?> service, Object id) throws Throwable {
        return change(call, service, service.getResource(), id, Operation.UPDATE);
    }

    @Around("execution(public * dae.pc.voters.service.CrudService+.delete(..)) && target(service) && args(id)")
    public Object delete(ProceedingJoinPoint call, CrudService<?, ?, ?> service, Object id) throws Throwable {
        Object result = counted(service.getResource(), Operation.DELETE, () -> {
            check(AccessControl.requireUser(), service, service.getResource(), id, Operation.DELETE);
            return call.proceed();
        });
        metrics.recordChanged(service.getResource(), Operation.DELETE);
        return result;
    }

    @Around("@annotation(checked) && target(service)")
    public Object checked(ProceedingJoinPoint call, AccessChecked checked, CrudService<?, ?, ?> service) throws Throwable {
        String resource = checked.resource().isEmpty() ? service.getResource() : checked.resource();
        if (checked.byResult()) {
            Object done = counted(resource, checked.operation(), () -> {
                VoterPrincipal user = AccessControl.requireUser();
                require(user, service, resource, checked.operation());
                Object result = call.proceed();
                Object id = idOf(service, result);
                if (!exists(user, service, resource, id, checked.operation())) {
                    throw new NotFoundException(service.getResourceName(), id);
                }
                return result;
            });
            if (checked.operation() != Operation.READ) {
                metrics.recordChanged(resource, checked.operation());
            }
            return done;
        }
        Object id = call.getArgs()[0];
        if (checked.operation() == Operation.READ) {
            return counted(resource, Operation.READ, () -> {
                check(AccessControl.requireUser(), service, resource, id, Operation.READ);
                return call.proceed();
            });
        }
        return change(call, service, resource, id, checked.operation());
    }

    private Object change(ProceedingJoinPoint call, CrudService<?, ?, ?> service, String resource, Object id,
                          Operation operation) throws Throwable {
        Object changed = counted(resource, operation, () -> {
            VoterPrincipal user = AccessControl.requireUser();
            check(user, service, resource, id, operation);
            return inTransaction(() -> {
                Object result = call.proceed();
                checkResult(user, service, resource, id, operation);
                return result;
            });
        });
        metrics.recordChanged(resource, operation);
        return changed;
    }

    /**
     * Runs the call, counting it in voters_access_denied_total if it's refused, 403 Forbidden.
     */
    private <T> T counted(String resource, Operation operation, Body<T> call) throws Throwable {
        try {
            return call.run();
        } catch (AccessDeniedException e) {
            metrics.accessDenied(resource, operation);
            throw e;
        }
    }

    private interface Body<T> {
        T run() throws Throwable;
    }

    /**
     * The records the user can read: those their access allows, and the resource's public records if they can read
     * constituencies, 403 Forbidden if there are none.
     */
    private <E> Specification<E> readRestriction(VoterPrincipal user, CrudService<E, ?, ?> service, String resource) {
        Access access = accessControl.access(user, resource, Operation.READ);
        Specification<E> publicRecords = resource.equals(service.getResource())
                && !accessControl.access(user, "constituencies", Operation.READ).isNone()
                ? service.accessPolicy().publicRecords() : null;
        if (access.isNone()) {
            if (publicRecords == null) {
                throw new AccessDeniedException(denied(Operation.READ, service, resource));
            }
            return publicRecords;
        }
        Specification<E> restriction = accessControl.restriction(user, access, service.accessPolicy());
        return publicRecords == null || access.isAll() ? restriction : restriction.or(publicRecords);
    }

    /**
     * The user's access, 403 Forbidden if they can't perform the operation on any of the resource's records.
     */
    private Access require(VoterPrincipal user, CrudService<?, ?, ?> service, String resource, Operation operation) {
        Access access = accessControl.access(user, resource, operation);
        if (access.isNone()) {
            throw new AccessDeniedException(denied(operation, service, resource));
        }
        return access;
    }

    /**
     * 404 Not Found if the record doesn't exist or the user can't read it, 403 Forbidden if they can read it but can't
     * perform the operation on it.
     */
    private void check(VoterPrincipal user, CrudService<?, ?, ?> service, String resource, Object id, Operation operation) {
        if (exists(user, service, resource, id, operation)) {
            return;
        }
        if (operation == Operation.READ || !exists(user, service, service.getResource(), id, Operation.READ)) {
            throw new NotFoundException(service.getResourceName(), id);
        }
        throw new AccessDeniedException(denied(operation, service, resource));
    }

    /**
     * 403 Forbidden if the created or changed record isn't one the user can perform the operation on, which rolls back
     * the change.
     */
    private void checkResult(VoterPrincipal user, CrudService<?, ?, ?> service, String resource, Object id,
                             Operation operation) {
        if (!exists(user, service, resource, id, operation)) {
            throw new AccessDeniedException("You can't " + verb(operation) + " this " + noun(service, resource)
                    + ", it would be outside the constituencies you have access to");
        }
    }

    /**
     * Whether the record exists and the user can perform the operation on it.
     */
    private <E, ID> boolean exists(VoterPrincipal user, CrudService<E, ?, ID> service, String resource, Object id,
                                   Operation operation) {
        Specification<E> restriction;
        if (operation == Operation.READ) {
            try {
                restriction = readRestriction(user, service, resource);
            } catch (AccessDeniedException e) {
                return false;
            }
        } else {
            Access access = accessControl.access(user, resource, operation);
            if (access.isNone()) {
                return false;
            }
            restriction = accessControl.restriction(user, access, service.accessPolicy());
        }
        return service.exists(cast(id), restriction);
    }

    @SuppressWarnings("unchecked")
    private static <D> Object idOf(CrudService<?, D, ?> service, Object dto) {
        return service.idOf((D) dto);
    }

    @SuppressWarnings("unchecked")
    private static <T> T cast(Object id) {
        return (T) id;
    }

    private static String denied(Operation operation, CrudService<?, ?, ?> service, String resource) {
        return "You don't have access to " + verb(operation) + " " + noun(service, resource) + " records";
    }

    private static String noun(CrudService<?, ?, ?> service, String resource) {
        return resource.equals(service.getResource()) ? service.getResourceName().toLowerCase() : resource;
    }

    private static String verb(Operation operation) {
        return switch (operation) {
            case READ -> "read";
            case CREATE -> "create";
            case UPDATE -> "change";
            case DELETE -> "delete";
            case GRANT -> "grant access to";
            case REVOKE -> "revoke access to";
        };
    }

    private interface Call {
        Object proceed() throws Throwable;
    }

    /**
     * Runs the call in a transaction, which the service's joins, so a failed check rolls back its change.
     */
    private Object inTransaction(Call call) throws Throwable {
        try {
            return transaction.execute(status -> {
                try {
                    return call.proceed();
                } catch (RuntimeException | Error e) {
                    throw e;
                } catch (Throwable e) {
                    throw new WrappedException(e);
                }
            });
        } catch (WrappedException e) {
            throw e.getCause();
        }
    }

    private static class WrappedException extends RuntimeException {
        WrappedException(Throwable cause) {
            super(cause);
        }
    }
}

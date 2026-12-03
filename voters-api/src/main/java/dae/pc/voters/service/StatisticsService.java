package dae.pc.voters.service;

import dae.pc.voters.dto.StatisticsDto;
import dae.pc.voters.security.Access;
import dae.pc.voters.security.AccessControl;
import dae.pc.voters.security.Operation;
import dae.pc.voters.security.VoterPrincipal;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Row counts for the dashboard and the CLI's stats command, of the records the signed in user can read. Resources
 * they can't read are left out.
 */
@Service
@Transactional(readOnly = true)
public class StatisticsService {

    // The resources, in the order they are shown, the API's paths, /api/<resource>
    private static final List<String> RESOURCES = List.of("voters", "citizens", "constituencies", "postcodes",
            "addresses", "places", "countries", "births", "marriages", "citizen-changes", "first-names", "surnames",
            "users");

    private final Map<String, CrudService<?, ?, ?>> services;
    private final AccessControl accessControl;

    @Autowired
    public StatisticsService(List<CrudService<?, ?, ?>> services, AccessControl accessControl) {
        this.services = services.stream().collect(Collectors.toMap(CrudService::getResource, Function.identity()));
        this.accessControl = accessControl;
    }

    public StatisticsDto statistics() {
        VoterPrincipal user = AccessControl.requireUser();
        Map<String, Long> counts = new LinkedHashMap<>();
        for (String resource : RESOURCES) {
            Long count = count(user, services.get(resource), null);
            if (count != null) {
                counts.put(resource, count);
            }
        }
        return new StatisticsDto(counts,
                orZero(count(user, services.get("voters"), (root, query, cb) -> cb.isTrue(root.get("openRegister")))),
                orZero(count(user, services.get("citizens"), (root, query, cb) -> cb.isNull(root.get("died")))),
                orZero(count(user, services.get("citizens"), (root, query, cb) -> cb.equal(root.get("gender"), "M"))),
                orZero(count(user, services.get("citizens"), (root, query, cb) -> cb.equal(root.get("gender"), "F"))));
    }

    /**
     * The number of the resource's records the user can read that match the filter, null if they can't read any.
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private Long count(VoterPrincipal user, CrudService service, Specification filter) {
        Access access = accessControl.access(user, service.getResource(), Operation.READ);
        if (access.isNone()) {
            return null;
        }
        Specification restriction = accessControl.restriction(user, access, service.accessPolicy());
        return service.count(filter != null ? restriction.and(filter) : restriction);
    }

    private static long orZero(Long count) {
        return count != null ? count : 0;
    }
}

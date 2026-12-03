package dae.pc.voters.service;

import dae.pc.voters.repository.BaseRepository;
import dae.pc.voters.security.ResourcePolicy;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.transaction.annotation.Transactional;

import java.lang.reflect.RecordComponent;
import java.util.Map;
import java.util.Objects;

/**
 * Create, read, update, delete and filtered list operations for an entity, exchanged with clients as a DTO.
 * Subclasses map between the entity and the DTO and define the list filters and access policy. The public operations
 * are access controlled by security.AccessControlAspect, which supplies list's access restriction.
 *
 * @param <E>  the entity
 * @param <D>  the DTO
 * @param <ID> the entity's id type
 */
@Transactional
public abstract class CrudService<E, D, ID> {

    protected final BaseRepository<E, ID> repository;
    private final String resourceName;
    private final String resource;

    /**
     * @param resourceName the resource's name in messages, e.g. Voter
     * @param resource     the resource, its API path, /api/&lt;resource&gt;, and its name in scopes, e.g. voters
     */
    protected CrudService(BaseRepository<E, ID> repository, String resourceName, String resource) {
        this.repository = repository;
        this.resourceName = resourceName;
        this.resource = resource;
    }

    /** Converts an entity to its DTO. */
    protected abstract D toDto(E entity);

    /** A new, empty entity. */
    protected abstract E newEntity();

    /** Copies the DTO's writable fields to the entity, resolving references to other entities. */
    protected abstract void apply(D dto, E entity);

    /** The list filters for the request's query parameters, all records by default. Every list also has an id filter. */
    protected Specification<E> filter(Filters<E> filters) {
        return filters.build();
    }

    /** The list order if the request does not give one. */
    protected Sort defaultSort() {
        return Sort.by("id");
    }

    /** How the records relate to constituencies and citizens, by default they are in no constituency. */
    public ResourcePolicy<E> accessPolicy() {
        return ResourcePolicy.national();
    }

    /** Called after a record is created or updated, before the change is committed. */
    protected void saved(E entity) {
    }

    /**
     * A page of the records matching the request's filters.
     *
     * @param access the records the user can read, set by AccessControlAspect, callers pass null
     */
    @Transactional(readOnly = true)
    public Page<D> list(Map<String, String> params, Pageable pageable, Specification<E> access) {
        Objects.requireNonNull(access, "The access restriction, set by AccessControlAspect");
        if (pageable.getSort().isUnsorted()) {
            pageable = PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), defaultSort());
        }
        Filters<E> filters = new Filters<>(params);
        return repository.findAll(filter(filters).and(byId(filters.get("id"))).and(access), pageable).map(this::toDto);
    }

    @Transactional(readOnly = true)
    public D get(ID id) {
        return toDto(find(id));
    }

    public D create(D dto) {
        E entity = newEntity();
        apply(dto, entity);
        entity = repository.saveAndFlush(entity);
        saved(entity);
        return toDto(entity);
    }

    public D update(ID id, D dto) {
        E entity = find(id);
        apply(dto, entity);
        entity = repository.saveAndFlush(entity);
        saved(entity);
        return toDto(entity);
    }

    /**
     * Deletes the record, the database rejects it with a conflict if other records reference it.
     */
    public void delete(ID id) {
        repository.delete(find(id));
        repository.flush();
    }

    public String getResourceName() {
        return resourceName;
    }

    public String getResource() {
        return resource;
    }

    /**
     * Every list's id filter, the record with the id, the id is converted to the record's id type.
     */
    private Specification<E> byId(String id) {
        if (id == null) {
            return (root, query, cb) -> cb.conjunction();
        }
        return (root, query, cb) -> {
            var idAttribute = root.getModel().getId(root.getModel().getIdType().getJavaType());
            Class<?> type = idAttribute.getJavaType();
            Object value;
            try {
                value = type == Integer.class ? Integer.valueOf(id) : type == Long.class ? Long.valueOf(id) : id;
            } catch (NumberFormatException e) {
                throw new BadRequestException("id must be a number, not '" + id + "'");
            }
            return cb.equal(root.get(idAttribute.getName()), value);
        };
    }

    /**
     * Whether the record exists and matches the specification, e.g. a user's access restriction.
     */
    @Transactional(readOnly = true)
    public boolean exists(ID id, Specification<E> spec) {
        Specification<E> byId = (root, query, cb) ->
                cb.equal(root.get(root.getModel().getId(root.getModel().getIdType().getJavaType()).getName()), id);
        return repository.exists(byId.and(spec));
    }

    @Transactional(readOnly = true)
    public long count(Specification<E> spec) {
        return repository.count(spec);
    }

    /**
     * The DTO's record id, its id component by default.
     */
    @SuppressWarnings("unchecked")
    public ID idOf(D dto) {
        try {
            for (RecordComponent component : dto.getClass().getRecordComponents()) {
                if (component.getName().equals("id")) {
                    return (ID) component.getAccessor().invoke(dto);
                }
            }
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Can't read the id of " + dto, e);
        }
        throw new IllegalStateException(dto.getClass().getSimpleName() + " has no id, override idOf");
    }

    protected E find(ID id) {
        return repository.findById(id).orElseThrow(() -> new NotFoundException(resourceName, id));
    }

    /**
     * The referenced entity, null if the id is null, a bad request if it does not exist.
     */
    protected static <T, K> T reference(JpaRepository<T, K> repository, K id, String name) {
        if (id == null) {
            return null;
        }
        return repository.findById(id).orElseThrow(() -> new BadRequestException(name + " " + id + " does not exist"));
    }
}

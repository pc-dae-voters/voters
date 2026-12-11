package dae.pc.voters.controller;

import dae.pc.voters.service.CrudService;
import io.swagger.v3.oas.annotations.Parameter;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * Read only REST operations for a resource, GET /api/&lt;resource&gt; and GET /api/&lt;resource&gt;/{id}, see
 * CrudController.
 */
@CrossOrigin(origins = "*")
public abstract class ReadController<D, ID> {

    protected final CrudService<?, D, ID> service;

    protected ReadController(CrudService<?, D, ID> service) {
        this.service = service;
    }

    @GetMapping
    public Page<D> list(@Parameter(hidden = true) @RequestParam Map<String, String> params,
                        @PageableDefault(size = 20) Pageable pageable) {
        return service.list(params, pageable, null);
    }

    @GetMapping("/{id}")
    public D get(@PathVariable ID id) {
        return service.get(id);
    }
}

package com.therateam.therateam.controller;

import org.springframework.security.access.prepost.PreAuthorize;

import com.therateam.therateam.model.CatRol;
import com.therateam.therateam.service.CatRolService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/cat-roles")
@RequiredArgsConstructor
public class CatRolController {

    private final CatRolService service;

    @GetMapping
    public List<CatRol> getAll() { return service.findAll(); }

    @GetMapping("/{id}")
    public ResponseEntity<CatRol> getById(@PathVariable Long id) {
        return service.findById(id).map(ResponseEntity::ok).orElse(ResponseEntity.notFound().build());
    }

    @PreAuthorize("hasAuthority('MODULO_SEGURIDAD_CREAR')")
    @PostMapping
    public ResponseEntity<CatRol> create(@RequestBody CatRol rol) {
        return ResponseEntity.status(HttpStatus.CREATED).body(service.save(rol));
    }

    @PreAuthorize("hasAuthority('MODULO_SEGURIDAD_EDITAR')")
    @PutMapping("/{id}")
    public ResponseEntity<CatRol> update(@PathVariable Long id, @RequestBody CatRol rol) {
        return service.update(id, rol).map(ResponseEntity::ok).orElse(ResponseEntity.notFound().build());
    }

    @PreAuthorize("hasAuthority('MODULO_SEGURIDAD_ELIMINAR')")
    @DeleteMapping("/{id}")
    /** Sigue siendo DELETE y sigue devolviendo 204, pero lo que hace es dar de baja. */
    public ResponseEntity<Void> darDeBaja(@PathVariable Long id) {
        return service.darDeBaja(id)
                ? ResponseEntity.noContent().build()
                : ResponseEntity.notFound().build();
    }
}

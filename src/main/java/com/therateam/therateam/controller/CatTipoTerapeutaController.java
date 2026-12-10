package com.therateam.therateam.controller;

import org.springframework.security.access.prepost.PreAuthorize;

import com.therateam.therateam.model.CatTipoTerapeuta;
import com.therateam.therateam.service.CatTipoTerapeutaService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/cat-tipos-terapeuta")
@RequiredArgsConstructor
public class CatTipoTerapeutaController {

    private final CatTipoTerapeutaService service;

    @GetMapping
    public List<CatTipoTerapeuta> getAll() { return service.findAll(); }

    @GetMapping("/{id}")
    public ResponseEntity<CatTipoTerapeuta> getById(@PathVariable Long id) {
        return service.findById(id).map(ResponseEntity::ok).orElse(ResponseEntity.notFound().build());
    }

    @PreAuthorize("hasAuthority('MODULO_CONFIGURACIONES_CREAR')")
    @PostMapping
    public ResponseEntity<CatTipoTerapeuta> create(@RequestBody CatTipoTerapeuta tipo) {
        return ResponseEntity.status(HttpStatus.CREATED).body(service.save(tipo));
    }

    @PreAuthorize("hasAuthority('MODULO_CONFIGURACIONES_EDITAR')")
    @PutMapping("/{id}")
    public ResponseEntity<CatTipoTerapeuta> update(@PathVariable Long id, @RequestBody CatTipoTerapeuta tipo) {
        return service.update(id, tipo).map(ResponseEntity::ok).orElse(ResponseEntity.notFound().build());
    }

    @PreAuthorize("hasAuthority('MODULO_CONFIGURACIONES_ELIMINAR')")
    @DeleteMapping("/{id}")
    /** Sigue siendo DELETE y sigue devolviendo 204, pero lo que hace es dar de baja. */
    public ResponseEntity<Void> darDeBaja(@PathVariable Long id) {
        return service.darDeBaja(id)
                ? ResponseEntity.noContent().build()
                : ResponseEntity.notFound().build();
    }
}

package com.therateam.therateam.controller;

import org.springframework.security.access.prepost.PreAuthorize;

import com.therateam.therateam.model.CatMetodoPago;
import com.therateam.therateam.service.CatMetodoPagoService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/cat-metodos-pago")
@RequiredArgsConstructor
public class CatMetodoPagoController {

    private final CatMetodoPagoService service;

    @GetMapping
    public List<CatMetodoPago> getAll() { return service.findAll(); }

    @GetMapping("/{id}")
    public ResponseEntity<CatMetodoPago> getById(@PathVariable Long id) {
        return service.findById(id).map(ResponseEntity::ok).orElse(ResponseEntity.notFound().build());
    }

    @PreAuthorize("hasAuthority('MODULO_CONFIGURACIONES_CREAR')")
    @PostMapping
    public ResponseEntity<CatMetodoPago> create(@RequestBody CatMetodoPago metodo) {
        return ResponseEntity.status(HttpStatus.CREATED).body(service.save(metodo));
    }

    @PreAuthorize("hasAuthority('MODULO_CONFIGURACIONES_EDITAR')")
    @PutMapping("/{id}")
    public ResponseEntity<CatMetodoPago> update(@PathVariable Long id, @RequestBody CatMetodoPago metodo) {
        return service.update(id, metodo).map(ResponseEntity::ok).orElse(ResponseEntity.notFound().build());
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

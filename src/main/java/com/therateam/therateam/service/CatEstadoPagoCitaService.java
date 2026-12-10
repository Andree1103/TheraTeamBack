package com.therateam.therateam.service;

import com.therateam.therateam.model.CatEstadoPagoCita;
import com.therateam.therateam.repository.CatEstadoPagoCitaRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;

@Service
@RequiredArgsConstructor
public class CatEstadoPagoCitaService {

    private final CatEstadoPagoCitaRepository repository;

    public List<CatEstadoPagoCita> findAll() { return repository.findAll(); }

    public Optional<CatEstadoPagoCita> findById(Long id) { return repository.findById(id); }

    public CatEstadoPagoCita save(CatEstadoPagoCita estadoPagoCita) { return repository.save(estadoPagoCita); }

    public Optional<CatEstadoPagoCita> update(Long id, CatEstadoPagoCita data) {
        return repository.findById(id).map(existing -> {
            existing.setKey(data.getKey());
            existing.setNombre(data.getNombre());
            existing.setColor(data.getColor());
            return repository.save(existing);
        });
    }

    /**
     * Este catalogo no se toca, ni borrando ni dando de baja.
     *
     * Sus cinco filas —SIN_PAGO, PAGADA, PARCIAL, A_CREDITO, DESCONTADA— son la maquinaria con la
     * que se calcula lo cobrado de una cita, y el codigo las busca por clave. No es configuracion
     * del negocio: no aparece como pestaña en Configuraciones y la tabla ni siquiera tiene columna
     * `activo`. Antes el DELETE moria contra la llave foranea de citas y en pantalla salia "Error
     * al eliminar"; ahora al menos dice que pasa.
     */
    public boolean darDeBaja(Long id) {
        if (!repository.existsById(id)) return false;
        throw new IllegalArgumentException(
                "Los estados de pago de una cita son parte del funcionamiento del sistema y no se"
                + " pueden quitar: el calculo de lo cobrado los busca por su clave.");
    }
}
